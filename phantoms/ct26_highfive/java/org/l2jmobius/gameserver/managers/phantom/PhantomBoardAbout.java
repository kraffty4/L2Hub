// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Drop;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Enchant;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Life;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Loss;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Pair;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Professions;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Rates;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Rules;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Scale;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Schedule;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Services;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.Snapshot;
import org.l2jmobius.gameserver.managers.phantom.PhantomServerFacts.World;

/** «О сервере» для обеих рамок доски. Сведения и расчёты находятся в PhantomServerFacts. */
public final class PhantomBoardAbout
{
	private static final String DOT = " · ";
	private final boolean _en;

	private PhantomBoardAbout(boolean en)
	{
		_en = en;
	}

	public static String content(Player player)
	{
		return render(PhantomServerFacts.read(player.getLevel()), PhantomSpeech.en());
	}

	static String render(Snapshot facts, boolean en)
	{
		final PhantomBoardAbout page = new PhantomBoardAbout(en);
		return page.rates(facts.world(), facts.rates()) + page.services(facts.services(), facts.life())
			+ page.rules(facts.rules(), facts.schedule())
			+ PhantomBoardSheet.buttons(PhantomBoardSheet.small(en ? "Commands" : "Команды", "_bbshubhelp", 165));
	}

	private String t(String ru, String en)
	{
		return _en ? en : ru;
	}

	private static String number(double value)
	{
		if (!Double.isFinite(value))
		{
			return "?";
		}
		if ((value != 0) && ((Math.abs(value) < 0.0001) || (Math.abs(value) >= 1000000)))
		{
			return BigDecimal.valueOf(value).round(new java.math.MathContext(5)).stripTrailingZeros().toString();
		}
		return BigDecimal.valueOf(value).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
	}

	private static String x(float value)
	{
		return "x" + number(value);
	}

	// Между словами с числами клиент съедает часть пробелов. В длинном перечне разрешаем перенос у разделителя.
	private static String phrase(String text)
	{
		final String joined = text.replace(" ", "&nbsp;");
		if (text.length() <= 60)
		{
			return joined;
		}
		return joined.replace(",&nbsp;", ", ").replace("&nbsp;·&nbsp;", DOT);
	}

	private static String row(String text)
	{
		return row(text, null);
	}

	private static String row(String text, String color)
	{
		final String value = phrase(text);
		return PhantomBoardSheet.row(PhantomBoardSheet.text(PhantomBoardSheet.CARD, color == null ? value : PhantomBoard.color(color, value)));
	}

	private String normal()
	{
		return t("как на официале", "retail");
	}

	private String mode(String id)
	{
		return switch (id)
		{
			case "hardcore" -> t("Хардкор", "Hardcore");
			case "x10" -> "x10";
			case "pvpcraft" -> t("PvP-крафт", "PvP-craft");
			case "pvp" -> "PvP";
			case "live" -> t("Живой сервер", "Live server");
			default -> t("Свои настройки", "Custom settings");
		};
	}

	private String headline(World world)
	{
		final List<String> title = new ArrayList<>();
		title.add("High Five");
		title.add("L2Hub" + (world.launch().version().isEmpty() ? "" : " " + world.launch().version()));
		world.launch().modes().forEach(id -> title.add(mode(id)));
		if (world.day() > 0)
		{
			title.add(t("День ", "Day ") + world.day());
		}
		return phrase(String.join(DOT, title));
	}

	private String pair(Pair rates)
	{
		return rates.xp() == rates.sp() ? t("Опыт и SP ", "XP and SP ") + x(rates.xp())
			: t("Опыт ", "XP ") + x(rates.xp()) + ", SP " + x(rates.sp());
	}

	private String xp(Scale scale)
	{
		String value = pair(scale.current());
		if (scale.byLevel())
		{
			value = t("Ур. ", "Lv. ") + scale.level() + "   " + value;
			if (scale.next() != null)
			{
				value += DOT + t("с ", "from Lv. ") + scale.nextLevel() + "   " + pair(scale.next());
			}
		}
		return value;
	}

	private String drop(Drop d)
	{
		return x(d.amount()) + (d.chance() == d.amount() ? "" : t(", шанс ", ", chance ") + x(d.chance()));
	}

	private String rates(World world, Rates r)
	{
		final StringBuilder rows = new StringBuilder();
		rows.append(row(xp(r.scale()), PhantomBoard.HOT));
		final Drop base = new Drop(1, 1);
		if (!r.guaranteed() && base.equals(r.adena()) && base.equals(r.loot()) && base.equals(r.spoil()) && base.equals(r.raid()))
		{
			rows.append(row(t("Адена, дроп, спойл и рейд-боссы", "Adena, drops, spoil and raid bosses") + " x1" + DOT + normal()));
		}
		else
		{
			final String adena = r.guaranteed() ? x(r.adena().amount()) + t(", с мобов 100%", ", 100% from mobs") : drop(r.adena());
			rows.append(row(t("Адена ", "Adena ") + adena + DOT + t("Дроп ", "Drops ") + drop(r.loot())));
			rows.append(row(t("Спойл ", "Spoil ") + drop(r.spoil()) + DOT + t("Рейд-боссы ", "Raid bosses ") + drop(r.raid())));
		}
		rows.append(row(t("Квесты", "Quests") + DOT + pair(r.quests()) + DOT + t("Адена ", "Adena ") + x(r.questAdena()) + DOT + t("Предметы ", "Items ") + x(r.questItems())));
		final String bonus = ((r.party().xp() == 1) && (r.party().sp() == 1)) ? normal()
			: r.party().xp() == r.party().sp() ? x(r.party().xp()) : pair(r.party());
		final String vitality = r.vitality().isEmpty() ? t("выкл.", "off") : String.join(" / ", r.vitality().stream().map(PhantomBoardAbout::x).toList());
		rows.append(row(t("Бонус пати ", "Party bonus ") + bonus + DOT + t("Виталити ", "Vitality ") + vitality));
		if (world.people() >= 0)
		{
			rows.append(row(t("Игроков ", "Players ") + world.people() + DOT + t("Пешек ", "Pawns ") + world.pawns()));
		}
		return PhantomBoardSheet.card(headline(world), rows.toString());
	}

	private String classes(Professions p)
	{
		final List<String> master = new ArrayList<>();
		if (p.first())
		{
			master.add("1");
		}
		if (p.second())
		{
			master.add("2");
		}
		if (p.third())
		{
			master.add("3");
		}
		if (master.isEmpty())
		{
			return t("Профессии по квестам", "Class quests required");
		}
		return t("Профессии у мастера ", "Class master ") + String.join(", ", master)
			+ (master.size() == 3 ? "" : t(", остальные по квесту", ", others by quest"));
	}

	private String travel(Services s)
	{
		if (s.price() <= 0)
		{
			return t("Телепорт бесплатно", "Free teleport");
		}
		return t("Телепорт ", "Teleport ") + s.price() + (s.currency() == 57 ? t(" аден", " adena") : t(" шт. предмета #", " of item #") + s.currency());
	}

	private String services(Services s, Life life)
	{
		final List<String> on = new ArrayList<>();
		final List<String> off = new ArrayList<>();
		(s.buffer() ? on : off).add(t("баффер", "buffer"));
		(s.shop() ? on : off).add(t("GM-шоп", "GM shop"));
		(s.heal() ? on : off).add(t("хил", "heal"));
		(s.autoPlay() ? on : off).add(t("автобой", "auto-play"));
		(s.learn() ? on : off).add(t("автоумения", "auto-learn"));
		(s.alts() ? on : off).add(t("свои герои .alt", "own heroes .alt"));
		if (s.loot() == s.raidLoot())
		{
			(s.loot() ? on : off).add(t("автолут", "auto-loot"));
		}
		else
		{
			on.add(s.loot() ? t("автолут без РБ", "auto-loot except raids") : t("автолут только РБ", "raid auto-loot only"));
		}
		if (!s.teleport())
		{
			off.add(t("телепорт", "teleport"));
		}
		final List<String> enabled = new ArrayList<>();
		(life.horde() ? enabled : off).add(t("орда", "horde"));
		if (life.pawns())
		{
			(life.forts() ? enabled : off).add(t("форты", "forts"));
			(life.sorties() ? enabled : off).add(t("вылазки", "sorties"));
			(life.raids() ? enabled : off).add(t("рейды", "raids"));
			(life.twinks() ? enabled : off).add(t("твинки", "alts"));
			if (life.pk())
			{
				enabled.add(life.players() ? t("ПК и против игроков", "PK includes players") : t("ПК между пешками", "pawn PK only"));
			}
			else
			{
				off.add(t("ПК пешек", "pawn PK"));
			}
			(life.quests() || life.realQuests() ? enabled : off).add(life.realQuests() ? t("настоящие квесты", "real quests") : t("квесты пешек", "pawn quests"));
		}
		else
		{
			off.add(t("пешки", "pawns"));
		}
		final StringBuilder rows = new StringBuilder();
		if (!on.isEmpty())
		{
			rows.append(row(t("Есть ", "On ") + String.join(", ", on)));
		}
		final String windows = s.windows() > 0 ? String.valueOf(s.windows()) : t("без лимита", "unlimited");
		rows.append(row((s.teleport() ? travel(s) + DOT : "") + t("Окон с IP ", "Clients per IP ") + windows + DOT + t("Героев на аккаунт ", "Characters per account ") + s.characters()));
		final String sub = s.maxSubclasses() <= 0 ? t("Сабклассы выкл.", "Subclasses off")
			: s.subclass() ? t("Сабкласс без квеста", "No subclass quest") : t("Сабкласс по квесту", "Subclass quest required");
		rows.append(row(sub + DOT + classes(s.professions())));
		if (!enabled.isEmpty())
		{
			rows.append(row(t("В мире ", "World ") + String.join(", ", enabled)));
		}
		if (life.pawns())
		{
			rows.append(row(life.brain() ? t("Пешки говорят через модель и по заготовкам", "Pawn chat uses a model and preset lines")
				: t("Пешки говорят заготовками", "Pawn chat uses preset lines")));
		}
		if (!off.isEmpty())
		{
			rows.append(row(t("Выкл. ", "Off ") + String.join(", ", off), PhantomBoard.NOTE));
		}
		return PhantomBoardSheet.card(t("Удобства и жизнь мира", "Services and world activity"), rows.toString());
	}

	private String loss(Loss loss)
	{
		return loss.chance() <= 0 ? t("нет", "none")
			: loss.chance() + t("% (до ", "% (up to ") + loss.limit() + ")";
	}

	private String risk(Enchant enchant)
	{
		if (enchant == null)
		{
			return t("нет данных", "unknown");
		}
		return "+" + enchant.safe() + t(" безопасно, на +", " safe, +") + (enchant.safe() + 1) + " " + number(enchant.chance()) + "%";
	}

	private String enchant(Rules rules)
	{
		final Map<Enchant, List<String>> groups = new LinkedHashMap<>();
		groups.computeIfAbsent(rules.weapon(), key -> new ArrayList<>()).add(t("физ.", "physical"));
		groups.computeIfAbsent(rules.staff(), key -> new ArrayList<>()).add(t("маг.", "magic"));
		groups.computeIfAbsent(rules.armor(), key -> new ArrayList<>()).add(t("броня", "armor"));
		groups.computeIfAbsent(rules.full(), key -> new ArrayList<>()).add(t("Цельная броня", "Full armor"));
		final StringBuilder result = new StringBuilder();
		groups.forEach((values, kinds) ->
		{
			final String what = kinds.size() == 4 ? t("Заточка", "Enchant")
				: kinds.size() == 3 && !kinds.contains(t("Цельная броня", "Full armor")) ? t("Оружие и броня", "Weapons and armor")
				: String.join(", ", kinds);
			result.append(row(what + DOT + risk(values)));
		});
		return result.toString();
	}

	private String when(long epoch)
	{
		return epoch == 0 ? t("дата не назначена", "not scheduled")
			: epoch < 0 ? t("идёт", "in progress") : PhantomBoardSoon.when(epoch, ZonedDateTime.now(), _en);
	}

	private String rules(Rules r, Schedule dates)
	{
		final StringBuilder rows = new StringBuilder();
		rows.append(row(t("Флаг за удар по мирному ", "Flag vs unflagged ") + number(r.normalFlag() / 1000.0) + t(" с, в PvP ", " s, in PvP ")
			+ number(r.pvpFlag() / 1000.0) + t(" с", " s") + DOT + t("За PK дают карму", "PK gives karma")));
		rows.append(row(t("Потеря вещей от моба с ур. 5 — ", "Item loss to mobs from Lv. 5 — ") + loss(r.plain())
			+ DOT + t("Карма и ", "Karma and ") + r.pkLimit() + "+ PK — " + loss(r.karma())));
		rows.append(row(t("При смерти теряешь ", "Death costs ") + number(r.death()) + t("% опыта уровня", "% level XP")
			+ (r.karmaFactor() == 1 ? "" : t(", с кармой ", ", karma ") + x(r.karmaFactor())) + DOT + t("Шанс дебафа ", "Debuff chance ") + r.penalty() + t("% (база)", "% (base)")));
		final String champions = r.champions() ? (r.superChampions() ? t("обычные и супер", "regular and super") : t("обычные", "regular"))
			: (r.superChampions() ? t("супер", "super") : t("выкл.", "off"));
		final String karma = r.karmaLost() > 0 ? DOT + t("Снижение кармы за опыт x", "Karma decay per XP x") + number(1.0 / r.karmaLost()) : "";
		rows.append(row(t("Чемпионы ", "Champions ") + champions + karma));
		rows.append(enchant(r));
		final String siege = dates.siegeNow() ? t("идёт", "in progress") : when(dates.siege());
		final String olympiad = dates.olympiadOn() ? when(dates.olympiad()) : t("выкл.", "off");
		rows.append(row(t("Время сервера", "Server time") + DOT + t("Осада ", "Siege ") + siege + DOT + t("Олимпиада ", "Olympiad ") + olympiad));
		return PhantomBoardSheet.card(t("Правила", "Rules"), rows.toString());
	}
}
