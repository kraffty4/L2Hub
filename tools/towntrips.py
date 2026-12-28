# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Визиты охотников и плата за все их перелёты по одному java-логу. Без имён.

python -X utf8 tools/towntrips.py java0.log --seconds 735 --hunters 1000
python -X utf8 tools/towntrips.py java5.log --start 2026-12-15T13:15:00

Окно [начало, конец) по серверным часам. Заход считаем по результату дел, плату —
по времени успешного списания. «nothing to do» не исключает лавку и другие дела.
"""
import argparse
from collections import defaultdict
from datetime import datetime, timedelta
import json
from pathlib import Path
import re
from statistics import median

ENTRY = re.compile(r"enters town: ([\w ]+), slots (\d+)/(\d+), weight (\d+)/(\d+), since last (\d+) s")
RESULT = re.compile(r"\(\d+\) in [^:]+: (.*); \d+ adena\.$")
FEE = re.compile(r"paid teleport fee: (\d+) adena\.$")
REASONS = {
    "inventory pressure", "bag growth", "goods to sell", "revive", "low supplies",
    "out of ammo", "starter kit", "quest ready", "hero claim", "summon crystals",
    "town interval", "strategy town", "strategy store", "strategy BUY", "strategy SELL", "strategy afk",
}


def summary(visits):
    empty = [v for v in visits if v["empty"]]
    intervals = [v["interval"] for v in empty if v["interval"] is not None]
    return {
        "results": len(visits),
        "empty": len(empty),
        "empty_pct": round(100 * len(empty) / len(visits), 2) if visits else None,
        "empty_intervals": len(intervals),
        "empty_median_s": median(intervals) if intervals else None,
        "empty_within_70s": sum(n <= 70 for n in intervals),
        "empty_cancelled_gate": sum(v["cancelled"] for v in empty),
        "empty_weight_only": sum(v["weight_only"] for v in empty),
        "store_opened": sum(v["store"] for v in visits),
        "return_announced": sum(v["return"] for v in visits),
        "empty_return_announced": sum(v["return"] for v in empty),
    }


def measure(lines, start=None, seconds=3600, hunters=None):
    """У старых логов нет поводов и платы. Не выдавать неизвестную сумму за ноль."""
    pending, previous, current = {}, {}, {}
    groups = defaultdict(list)
    payments = []
    entries = cancelled = 0
    last = None
    for line in lines:
        if not re.match(r"^\d{4}\.\d\d\.\d\d \d\d:\d\d:\d\d,\d{3}", line):
            continue
        time = datetime.strptime(line[:23], "%Y.%m.%d %H:%M:%S,%f")
        last = time
        if start is None:
            if "PhantomManager: " in line and " entered the world at " in line:
                start = time
            else:
                continue
        if time >= start + timedelta(seconds=seconds):
            break
        if "PhantomHunterManager: " not in line:
            continue
        name, _, msg = line.split("PhantomHunterManager: ", 1)[1].strip().partition(" ")
        inside = time >= start
        if match := ENTRY.match(msg):
            reason, slots, limit, load, maximum, age = match.groups()
            cancelled_gate = "cancelled gatekeeper trip" in msg
            if inside:
                entries += 1
                cancelled += cancelled_gate
            current.pop(name, None)
            pending[name] = {
                "reason": reason if reason in REASONS else "other",
                # Первое "since last" считается со входа в мир.
                "interval": int(age) if name in previous else None,
                "cancelled": cancelled_gate,
                "weight_only": int(maximum) > 0 and int(load) >= int(maximum) // 2 and int(slots) * 10 < int(limit) * 7,
            }
            previous[name] = time
        elif match := RESULT.fullmatch(msg):
            visit = pending.pop(name, None)
            if visit is None:
                # До появления enters town доступен только интервал между итогами.
                interval = int((time - previous[name]).total_seconds()) if name in previous else None
                visit = dict(reason="unknown", interval=interval, cancelled=False, weight_only=False)
                previous[name] = time
            visit.update(empty=match[1] == "nothing to do", store=False)
            visit["return"] = False
            if inside:
                groups[visit["reason"]].append(visit)
            current[name] = visit
        elif match := FEE.fullmatch(msg):
            if inside:
                payments.append(int(match[1]))
        elif "logs off" in msg:
            for state in (pending, previous, current):
                state.pop(name, None)
        elif name in current:
            if msg.startswith(("opens a store in ", "opens a buy store in ")):
                current[name]["store"] = True
            elif msg.startswith("leaves town for "):
                # HunterTownRoads: на прежний спот, а ногами или от гейткипера — скажет следующая строка.
                current[name]["home"] = True
            elif msg.startswith(("teleports back to ", "walks back to ", "walks to ", "runs to gatekeeper ", "was killed by ")):
                visit = current.pop(name)
                visit["return"] = msg.startswith("teleports back to ") or (visit.pop("home", False) and msg.startswith("runs to gatekeeper "))
    if start is None or last is None or last < start:
        raise ValueError("Не найдено начало окна. Укажите --start по времени журнала.")
    complete = last >= start + timedelta(seconds=seconds)
    return {
        "start": start.isoformat(timespec="milliseconds"),
        "seconds": seconds,
        "complete": complete,
        "entries": entries,
        "cancelled_gate": cancelled,
        "all": summary([v for visits in groups.values() for v in visits]),
        "reasons": {key: summary(visits) for key, visits in sorted(groups.items())},
        "fee_records": len(payments),
        "paid_adena": sum(payments) if payments else None,
        "hunters": hunters,
        "adena_per_hunter_hour": round(sum(payments) * 3600 / seconds / hunters, 2) if complete and payments and hunters else None,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("log", type=Path)
    parser.add_argument("--start", type=datetime.fromisoformat, help="по умолчанию первый entered the world at")
    parser.add_argument("--seconds", type=int, default=3600)
    parser.add_argument("--hunters", type=int, help="размер группы для нормировки платы")
    args = parser.parse_args()
    if args.seconds <= 0 or (args.hunters is not None and args.hunters <= 0):
        parser.error("Длительность и размер группы должны быть положительными.")
    with args.log.open(encoding="utf8", errors="replace") as lines:
        result = measure(lines, args.start, args.seconds, args.hunters)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
