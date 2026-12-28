// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Mate;

/**
 * Живая пати глазами головы пачки: кто рядом и кто на что годится. Сами решения о мире не знают ({@link PhantomPartyPlan}, {@link PhantomPackPower}), переводит этот класс.
 */
final class PhantomPartyRoster
{
	/** Дальше этого он в бою не помощник. */
	private static final int NEAR = 3000;
	/** Выбор места спрашивает о сотнях спотов подряд: состав за это время не меняется. */
	private static final long FRESH = 5000;
	/** С этого уровня по классу видно, кем он стал. */
	private static final int BRANCH_LEVEL = 40;
	private static final int AGGRESSION = 28;
	private static final int SPOIL = 254;

	private static final Pattern TANKS = Pattern.compile("(?:ELVEN_|PALUS_|TEMPLE_|SHILLIEN_|PHOENIX_|HELL_)?KNIGHT|PALADIN|DARK_AVENGER|(?:EVA|SHILLIEN)_TEMPLAR");
	private static final Pattern HEALERS = Pattern.compile("CLERIC|BISHOP|CARDINAL");
	private static final Pattern ELDERS = Pattern.compile("(?:SHILLIEN_)?(?:ORACLE|ELDER)|(?:EVA|SHILLIEN)_SAINT");
	private static final Pattern BUFFERS = Pattern.compile("PROPHET|HIEROPHANT");
	private static final Pattern SHAMANS = Pattern.compile("ORC_SHAMAN|OVERLORD|DOMINATOR|WARCRYER|DOOMCRYER");
	private static final Pattern BARDS = Pattern.compile("SWORD_?SINGER|SWORD_MUSE|BLADE_?DANCER|SPECTRAL_DANCER");
	private static final Pattern POLEARMS = Pattern.compile("WARLORD|DREADNOUGHT");
	private static final Pattern DAGGERS = Pattern.compile("ROGUE|TREASURE_HUNTER|ADVENTURER|ELVEN_SCOUT|PLAINS_WALKER|WIND_RIDER|ASSASSIN|ABYSS_WALKER|GHOST_HUNTER");
	private static final Pattern ARCHERS = Pattern.compile("HAWKEYE|SAGITTARIUS|SILVER_RANGER|MOONLIGHT_SENTINEL|PHANTOM_RANGER|GHOST_SENTINEL|ARBALESTER|TRICKSTER");
	private static final Pattern SUMMONERS = Pattern.compile("WARLOCK|ARCANA_LORD|(?:ELEMENTAL|PHANTOM)_SUMMONER|(?:ELEMENTAL|SPECTRAL)_MASTER");
	private static final Pattern DWARVES = Pattern.compile("DWARVEN_FIGHTER|SCAVENGER|BOUNTY_HUNTER|FORTUNE_SEEKER|ARTISAN|WARSMITH|MAESTRO");

	private record Known(long until, List<Mate> mates)
	{
	}

	private static final Map<Integer, Known> ROSTERS = new ConcurrentHashMap<>();

	private PhantomPartyRoster()
	{
	}

	/** Живые из пати рядом с ним, он сам в том числе. */
	static List<Mate> near(Player player, long now)
	{
		final Known known = ROSTERS.get(player.getObjectId());
		if ((known != null) && (now < known.until()))
		{
			return known.mates();
		}
		// Пати могут распустить из другого потока: спрашиваем о ней один раз.
		final Party party = player.getParty();
		final List<Mate> mates = new ArrayList<>();
		for (Player member : party != null ? party.getMembers() : List.of(player))
		{
			if (!member.isDead() && (member.getInstanceId() == player.getInstanceId()) && ((member == player) || (member.calculateDistance2D(player) <= NEAR)))
			{
				mates.add(mate(member));
			}
		}
		ROSTERS.put(player.getObjectId(), new Known(now + FRESH, List.copyOf(mates)));
		return mates;
	}

	/** Те же люди глазами подмены лекаря ({@link PhantomStandIn}). */
	static List<PhantomStandIn.Near> stand(List<Player> members)
	{
		return members.stream().map(PhantomPartyRoster::stand).toList();
	}

	static PhantomStandIn.Near stand(Player member)
	{
		return new PhantomStandIn.Near(member.getObjectId(), kindOf(member), member.getLevel(), (int) ((member.getCurrentMp() * 100) / Math.max(1, member.getMaxMp())), member.isDead(), !PhantomCompanionManager.living(member) && PhantomSupport.canStandIn(member));
	}

	/** Забыть устаревшее. */
	static void clean(long now)
	{
		ROSTERS.values().removeIf(known -> now >= known.until());
	}

	private static Mate mate(Player member)
	{
		final Kind kind = kindOf(member);
		final boolean support = (kind == Kind.HEALER) || (kind == Kind.ELDER) || (kind == Kind.BUFFER) || (kind == Kind.SHAMAN);
		return new Mate(member.getObjectId(), kind, member.getLevel(), PhantomCompanionManager.living(member), true,
			member.getKnownSkill(PhantomCompat.professionSkillId(member, AGGRESSION)) != null, support && !PhantomHunterOutfit.caster(member), PhantomCompat.servitor(member) != null,
			PhantomSupport.raises(member), false, member.getKnownSkill(SPOIL) != null);
	}

	/**
	 * Кем он играет. У пешки ветка известна заранее, по классу второй профессии: профет с двадцатого по сороковой ходит в классе клерика, и по нему его приняли бы за лекаря.
	 */
	static Kind kindOf(Player member)
	{
		final PhantomTemplate template = PhantomCompanionManager.living(member) ? null : PhantomData.getInstance().getTemplate(member.getName());
		final PlayerClass grown = template == null ? null : PlayerClass.getPlayerClass(template.getClassId(Math.max(BRANCH_LEVEL, member.getLevel())));
		return grown != null ? kind(grown.name(), grown.isMage()) : kind(member.getPlayerClass().name(), member.getPlayerClass().isMage());
	}

	/** Роль по имени класса; младшая профессия — по ветке, если она уже видна. */
	static Kind kind(String playerClass, boolean mage)
	{
		return is(TANKS, playerClass) ? Kind.TANK : is(HEALERS, playerClass) ? Kind.HEALER : is(ELDERS, playerClass) ? Kind.ELDER : is(BUFFERS, playerClass) ? Kind.BUFFER : is(SHAMANS, playerClass) ? Kind.SHAMAN
			: is(BARDS, playerClass) ? Kind.BARD : is(POLEARMS, playerClass) ? Kind.POLEARM : is(DAGGERS, playerClass) ? Kind.DAGGER : is(ARCHERS, playerClass) ? Kind.ARCHER : is(SUMMONERS, playerClass) ? Kind.SUMMONER
			: is(DWARVES, playerClass) ? Kind.DWARF : mage ? Kind.MAGE : Kind.WARRIOR;
	}

	private static boolean is(Pattern classes, String playerClass)
	{
		return classes.matcher(playerClass).matches();
	}
}
