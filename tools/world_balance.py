# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Баланс сценариев «Конструктора мира» High Five: часы до 40, 61, 76 и 85, адена на снаряжение и соски, дроп, спойл и соседи-пешки.

Считает по датапаку сборки и launcher/l2hub/world_recipes.json, серверу и базе не нужен. Игрок — один воин в оружии своего грейда,
бьёт мобов L-2..L (медиана по обычным мобам, которые стоят в мире и рассчитаны на одного: HP не больше ×2):
- удар — формула Mobius (76 × P.Atk × 2 с соской / P.Def), P.Atk оружия берётся из таблицы охотников, прибавка от умений и пассивок
  (--skill-power) и доля отдыха (--rest) — допущения. Баффер у гейткиперов ускоряет бой в --buff-power раз;
- доход — подобранная адена плюс добыча, сданная NPC за полцены. Количество считается как в NpcTemplate: число × рейт с отбрасыванием
  дробной части, поэтому множитель ×0,8 обнуляет всё, что падает по одной штуке;
- цена грейда — медиана наборов охотников этого грейда и самая дешёвая бижутерия. «Хватает» — доход за уровни грейда минус соски,
  делённый на эту цену: 1 — к концу грейда собран один полный набор.
  «Часов на набор» — сколько часов охоты у конца грейда стоит один набор после сосок.
Часы зависят от допущений прямо, отношения между сценариями и «хватает» — почти нет. Пати, смерти и крафт не считаются. Vitality считается
только в днях до уровня: за убийство уходит 0,6 × 100 × опыт / (9 × уровень²) очков, за минуту не в игре возвращается 4 (PlayerStat, EnterWorld).

Пешки: живьём — столько же опыта с моба, но --hunter-kills убийств в час (замер, docs/PHANTOMS.md, 4.15); простой — таблица часов
PhantomOfflineWorld, от рейтов не зависит. Темп мира умножает опыт живьём и простой, адену живьём — нет.

Запуск: python -X utf8 -I tools/world_balance.py <папка data сборки> [--play 3] [--server 3 8 24]
"""
import argparse
import json
import re
import statistics
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import hunter_economy as economy  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
RECIPES = ROOT / "launcher/l2hub/world_recipes.json"
MARKS = (40, 61, 76, 85)
GRADES = (("D", 20, 40), ("C", 40, 52), ("B", 52, 61), ("A", 61, 76), ("S", 76, 80), ("S80", 80, 84))
HP_SKILL = [1, 1.1, 1.21, 1.33, 1.46, 1.61, 1.77, 0.25, 0.5, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12]  # умение 4408
DEF_SKILL = [0.39, 0.43, 0.47, 0.52, 0.57, 0.63, 0.69, 0.76, 0.83, 0.91, 1, 1.1, 1.21, 1.33, 1.46, 1.61, 1.77, 1.94, 2.14, 2.35, 2.59, 10]  # 4412
ADENA = 57
VITALITY = ((17000, 3), (13000, 2.5), (2000, 2), (240, 1.5), (0, 1))  # очки → множитель опыта (Rates.ini)
CON = 1.58  # бонус CON 43 у мобов (statBonus.xml)


def amount(low: int, high: int, rate: float) -> float:
    """Среднее количество: Mobius берёт целое от low до high, умножает на рейт и отбрасывает дробную часть."""
    low, high = int(low), int(high)
    if high - low > 200:  # адена: дробная часть на сотнях не видна
        return (low + high) / 2 * rate
    return sum(int(n * rate + 1e-9) for n in range(low, high + 1)) / (high - low + 1)


def rates_of(book: dict, scenario: dict) -> dict:
    """Все рейты сценария: шансы, пати и темп — обычные, если он их не задаёт."""
    return {**{k: extra["usual"] for k, extra in book["extras"].items()}, **scenario["rates"]}


def spawned(data: Path) -> set[int]:
    ids = set()
    for file in (data / "spawns").rglob("*.xml"):
        ids.update(map(int, re.findall(r'<npc id="(\d+)"', file.read_text(encoding="utf-8-sig", errors="replace"))))
    return ids


class Data:
    def __init__(self, data: Path, phantoms: Path):
        self.items, self.exp, _, jewels = economy.load(data)
        levels = [int(e.get("level")) for e in ET.parse(data / "stats/players/experience.xml").getroot().iter("experience")]
        self.top = max(x for x in levels if x <= 85)
        alive = spawned(data)
        self.mobs = defaultdict(list)
        for file in (data / "stats/npcs").glob("*.xml"):
            for n in ET.parse(file).getroot().iter("npc"):
                got = n.find("acquire")
                exp = int(got.get("exp", "0")) if got is not None else 0
                vitals, defence = n.find("stats/vitals"), n.find("stats/defence")
                if n.get("type") != "Monster" or exp <= 0 or int(n.get("id")) not in alive or vitals is None or defence is None:
                    continue
                skills = {int(s.get("id")): int(s.get("level", "1")) for s in n.iter("skill") if s.get("id")}
                times = HP_SKILL[min(len(HP_SKILL), skills.get(4408, 1)) - 1]
                if times > 2:
                    continue
                level = int(n.get("level"))
                hp = float(vitals.get("hp")) * times * CON
                pdef = float(defence.get("physical")) * DEF_SKILL[min(len(DEF_SKILL), skills.get(4412, 11)) - 1] * (level + 89) / 100
                self.mobs[level].append((exp, hp * pdef, self.drops(n, "drop"), self.drops(n, "spoil")))
        # Набор грейда: медиана по таблице охотников (обычные вещи без особых) и пять украшений.
        gear, attack = defaultdict(list), defaultdict(list)
        power = self.weapon_power(data)
        for ph in ET.parse(phantoms).getroot().iter("phantom"):
            for g in ph.iter("gear"):
                pieces = [int(g.get(s)) for s in economy.SLOTS if g.get(s)]
                grade = economy.GRADE_LEVEL[g.get("grade")]
                if pieces and all(i in self.items for i in pieces):
                    gear[grade].append(sum(self.items[i]["price"] for i in pieces))
                    weapon = int(g.get("rhand", "0"))
                    if int(g.get("shots", "0")) in economy.SOULSHOTS and self.items.get(weapon, {}).get("wtype") in ("SWORD", "BLUNT"):
                        attack[grade].append(power.get(weapon, 0))
        self.gear = {g: statistics.median(v) + sum(self.items[jewels[min(g, 7)][k]]["price"] for k in economy.JEWEL_SLOTS if jewels[min(g, 7)][k])
                     for g, v in gear.items()}
        self.attack = {g: statistics.median(v) for g, v in attack.items() if v}

    def weapon_power(self, data: Path) -> dict[int, float]:
        out = {}
        for file in (data / "stats/items").glob("*.xml"):
            for it in ET.parse(file).getroot().findall("item"):
                found = next((s for s in it.iter("stat") if s.get("type") == "pAtk"), None)
                if found is not None:
                    out[int(it.get("id"))] = float(found.text or 0)
        return out

    def drops(self, npc, tag: str) -> list[tuple]:
        out = []
        for box in npc.iter(tag):
            groups = [(float(g.get("chance", "100")) / 100, g) for g in box.findall("group")] + [(1.0, box)]
            for chance, group in groups:
                for it in group.findall("item"):
                    iid = int(it.get("id"))
                    item = self.items.get(iid)
                    if iid != ADENA and (not item or item["price"] <= 0 or item["quest"] or not item["sellable"]):
                        continue
                    out.append((iid, int(it.get("min", "1")), int(it.get("max", "1")), chance * float(it.get("chance", "0")) / 100))
        return out


class World:
    """Один сценарий: рейты и есть ли баффер."""

    def __init__(self, data: Data, args, rates: dict, buffer: bool):
        self.d, self.args, self.rates, self.buffer = data, args, rates, buffer
        self.levels = {level: self.level(level) for level in range(1, data.top)}

    def hit(self, level: int) -> tuple[float, float]:
        """Урон в секунду на единицу P.Def и ударов в секунду."""
        grade = min(economy.expertise(level), max(self.d.attack))
        weapon = self.d.attack.get(grade) or self.d.attack[0]
        power = weapon * 1.2 * (level + 89) / 100 * (1 + (self.args.skill_power - 1) * min(1, level / 76))
        speed = 0.85 * (self.args.buff_power if self.buffer else 1)
        return 76 * power * 2 * speed, speed

    def level(self, level: int) -> dict:
        damage, speed = self.hit(level)
        pool = [m for lvl in range(max(1, level - 2), level + 1) for m in self.d.mobs[lvl]]
        rate = self.rates
        rows = []
        for exp, toughness, drop, spoil in pool:
            seconds = (toughness / damage + self.args.walk) / (1 - self.args.rest)
            adena = sum(amount(lo, hi, rate["adena"]) * c for i, lo, hi, c in drop if i == ADENA)
            loot = self.value([d for d in drop if d[0] != ADENA], rate["drop"], rate["dropchance"])
            rows.append((exp, seconds, adena, loot, self.value(spoil, rate["spoil"], rate["spoilchance"]), toughness / damage * speed))
        exp, seconds, adena, loot, spoil, hits = (statistics.median(r[i] for r in rows) for i in range(6))
        need = self.d.exp[level + 1] - self.d.exp[level]
        kills = need / (exp * rate["xp"])
        shot = self.d.items[economy.SOULSHOTS[economy.expertise(level)]]["price"]
        return {"kills": kills, "hours": kills * seconds / 3600, "adena": kills * adena, "loot": kills * loot / 2, "spoil": kills * spoil / 2,
                "shots": kills * max(1, hits) * shot, "mob": exp, "need": need}

    def value(self, drops: list, times: float, chance: float) -> float:
        return sum(amount(lo, hi, times) * min(1, c * chance) * self.d.items[i]["price"] for i, lo, hi, c in drops)

    def total(self, key: str, start: int, end: int) -> float:
        return sum(self.levels[level][key] for level in range(start, end))

    def covers(self, grade: str, start: int, end: int) -> float:
        """Сколько полных наборов грейда приносят его уровни после расходов на соски."""
        end = min(end, self.d.top)
        income = self.total("adena", start, end) + self.total("loot", start, end) - self.total("shots", start, end)
        return income / self.d.gear[economy.GRADE_LEVEL[grade]]

    def farm(self, grade: str, start: int, end: int) -> float:
        """Часов охоты на последнем уровне грейда за один полный набор."""
        row = self.levels[min(end, self.d.top) - 1]
        income = (row["adena"] + row["loot"] - row["shots"]) / row["hours"]
        return self.d.gear[economy.GRADE_LEVEL[grade]] / income if income > 0 else float("inf")

    def days(self, target: int, play: float) -> float:
        """Дней до уровня при play часах в день: полный запас Vitality на старте и отдых между сессиями."""
        points, spent = 20000.0, 0.0
        for level in range(1, target):
            row = self.levels[level]
            left, kill = 1.0, row["hours"] / row["kills"]
            cost = 60 * row["mob"] * self.rates["xp"] / (9 * level * level)
            while left > 1e-9:
                times = next(x for edge, x in VITALITY if points > edge or edge == 0) if self.args.vitality else 1
                part = min(left, max(0.02, kill / row["hours"] * times), (play - spent % play) * times / row["hours"])
                hours = part * row["hours"] / times
                points = max(1.0, points - hours / kill * cost * times)
                before = int(spent / play + 1e-9)
                spent += hours
                left -= part
                if int(spent / play + 1e-9) > before:
                    points = min(20000.0, points + (24 - play) * 240)
        return spent / play

    def pawn_hours(self, target: int, tempo: int, server: float, share: float) -> float:
        """Сколько дней пешке до уровня: server часов в день живьём, остальное — простой."""
        days = 0.0
        for level in range(1, target):
            row = self.levels[level]
            live = row["need"] / (row["mob"] * self.rates["xp"]) / self.args.hunter_kills
            idle = 0.25 + 16 * (min(level, 85) / 76) ** 3
            days += 1 / ((server / live + (24 - server) * share / idle) * tempo / 100)
        return days


def quests(data: Path, world: World) -> list[tuple]:
    """Опыт одноразовых заданий по полосам уровней: разбор addExpAndSp в скриптах, уровень — первый MIN_LEVEL или проверка getLevel()."""
    out = defaultdict(lambda: [0, 0])
    for file in (data / "scripts/quests").rglob("Q*.java"):
        text = file.read_text(encoding="utf-8-sig", errors="replace")
        rewards = [int(x) for x in re.findall(r"addExpAndSp\(\w+, (\d+), \d+\)", text)]
        level = re.search(r"MIN_LEVEL\s*=\s*(\d+)|MIN_LVL\s*=\s*(\d+)|getLevel\(\)\s*(?:<|>=)\s*(\d+)", text)
        if rewards and level and "exitQuest(false" in text:
            got = next(int(x) for x in level.groups() if x)
            band = next((b for b in ((1, 40), (40, 61), (61, 76), (76, 85)) if b[0] <= got < b[1]), None)
            if band:
                out[band][0] += 1
                out[band][1] += max(rewards)
    return [(band, n, exp / world.total("need", *band)) for band, (n, exp) in sorted(out.items())]


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("data", type=Path)
    ap.add_argument("--phantoms", type=Path, default=ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubPhantoms.xml")
    ap.add_argument("--skill-power", type=float, default=2.2, help="во сколько раз умения и пассивки к 76-му поднимают урон (допущение)")
    ap.add_argument("--buff-power", type=float, default=2.0, help="во сколько раз баффер ускоряет бой (допущение)")
    ap.add_argument("--walk", type=float, default=6, help="секунд до следующего моба (допущение)")
    ap.add_argument("--rest", type=float, default=0.25, help="доля времени на отдых, город и дорогу (допущение)")
    ap.add_argument("--hunter-kills", type=float, default=45, help="убийств в час у пешки (замер)")
    ap.add_argument("--play", type=float, default=3, help="часов в день играет человек")
    ap.add_argument("--server", type=float, nargs="+", default=[3, 8, 24], help="часов в день работает сервер, можно несколько")
    ap.add_argument("--no-vitality", dest="vitality", action="store_false", help="EnableVitality = False")
    ap.add_argument("--share", type=float, default=10, help="HunterOfflineWorldShare, %%")
    ap.add_argument("--tempo", type=int, nargs="*", default=[], help="какие ещё темпы мира показать")
    args = ap.parse_args()
    data = Data(args.data, args.phantoms)
    book = json.loads(RECIPES.read_text(encoding="utf-8"))
    worlds = {s["title"]: (s, World(data, args, rates_of(book, s), "buffer" in s["enabled"])) for s in book["scenarios"]}

    base = worlds["Старая школа"][1]
    print("Моб и убийство ×1 (медиана): уровень, опыт, адена, добыча NPC, убийств в час, убийств на уровень")
    for level in (10, 20, 30, 40, 52, 61, 70, 76, 80, 84):
        r = base.levels[level]
        print(f"  {level:>2} {r['mob']:>8.0f} {r['adena'] / r['kills']:>8.0f} {r['loot'] / r['kills']:>8.0f} {r['kills'] / r['hours']:>6.0f} {r['kills']:>10,.0f}")
    print("\nЦена грейда:", ", ".join(f"{g} {economy.money(data.gear[economy.GRADE_LEVEL[g]])}" for g, *_ in GRADES))
    print("Задания ×1: ", "; ".join(f"{a}–{b}: {n} шт., {share:.0%} опыта полосы" for (a, b), n, share in quests(args.data, base)))

    print(f"\n{'сценарий':<16} {'опыт':>5} {'адена':>5} {'дроп':>5} {'спойл':>5} |" + "".join(f" {'до ' + str(m):>7}" for m in MARKS) + " | "
          + " ".join(f"{g:>5}" for g, *_ in GRADES) + " | добыча спойл  соски")
    for title, (s, w) in worlds.items():
        r = s["rates"]
        loot = w.total("loot", 40, 76) / w.total("kills", 40, 76) / (base.total("loot", 40, 76) / base.total("kills", 40, 76))
        spoil = w.total("spoil", 40, 76) / w.total("kills", 40, 76) / (base.total("spoil", 40, 76) / base.total("kills", 40, 76))
        shots = w.total("shots", 20, 76) / (w.total("adena", 20, 76) + w.total("loot", 20, 76))
        print(f"{title:<16} {r['xp']:>5g} {r['adena']:>5g} {r['drop']:>5g} {r['spoil']:>5g} |"
              + "".join(f" {w.total('hours', 1, m):>7,.1f}" for m in MARKS) + " | "
              + " ".join(f"{w.covers(*g):>5.2f}" for g in GRADES) + f" | {'×%.2f' % loot:>6} {'×%.2f' % spoil:>5} {shots:>6.0%}")
    print("Столбцы грейдов — сколько полных наборов приносят уровни грейда; добыча и спойл — цена с одного убийства против ×1; соски — доля дохода.")

    print("\nЧасов охоты у конца грейда за один полный набор: " + " ".join(f"{g:>6}" for g, *_ in GRADES))
    for title, (_, w) in worlds.items():
        print(f"{title:<47} " + " ".join(f"{w.farm(*g):>6.1f}" for g in GRADES))

    print(f"\nДней до уровня: игрок {args.play:g} ч в день{', с Vitality' if args.vitality else ''}; пешка при простое {args.share:g} % "
          "и сервере, часов в день")
    heads = [f"{h:g} ч" for h in args.server]
    print(f"{'сценарий':<16} {'темп':>5} |" + "".join(f" {'игрок ' + str(m):>9}" + "".join(f" {h:>6}" for h in heads) for m in MARKS[:3]))
    for title, (s, w) in worlds.items():
        for tempo in dict.fromkeys((100, w.rates["tempo"], *args.tempo)):
            print(f"{title:<16} {tempo:>5} |" + "".join(f" {w.days(m, args.play):>9,.1f}" + "".join(
                f" {w.pawn_hours(m, tempo, h, args.share / 100):>6,.1f}" for h in args.server) for m in MARKS[:3]))


if __name__ == "__main__":
    main()
