# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Куда отнести знаки первой и второй профессий. Проверка и сборка подсказок из местных архивов Mobius.

python -X utf8 tools/profession_hints.py --check
python -X utf8 tools/profession_hints.py --write

Нужны закреплённые архивы хроник и JDK, ничего не загружаем. Файлы работающих серверов не читаем.
Условия приёма знаков проверяют обработчики village_master из самого датапака, без мира и базы.
"""
import argparse
import collections
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

import ru_pages
from market_towns import inside

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(ROOT / "launcher"))
from l2hub.patching import apply_file, parse_patch  # noqa: E402

PATCH = "0800-profession-hints.patch"
SECOND_PATCH = "0801-second-profession-hints.patch"
PREFIX = "dist/game/data/"
RU = "lang/ru/data/"
CHRONICLES = ("ct26_highfive", "epilogue", "interlude")
FIRST = {62, 63, *range(401, 419)}
SECOND = {64, 65, 66, *range(211, 234)}
QUESTS = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubProfessionQuests.xml"


def archive(home, cid):
    pin = json.loads((ROOT / "launcher/l2hub/mobius_pins.json").read_text("utf-8"))["chronicles"][cid]
    return home / "downloads" / f"{pin['build']}_{pin['commit'][:8]}.zip"


def component(path):
    if path.endswith("/PlayerClass.java") and path.startswith("java/"):
        return "PlayerClass.java"
    if not path.startswith(PREFIX):
        return None
    rel = path[len(PREFIX):]
    name = rel.removeprefix(RU)
    if name.startswith(("scripts/village_master/", "html/villagemaster/", "stats/npcs/", "spawns/")):
        return rel
    if name in ("zones/custom_town.xml", "CategoryData.xml"):
        return rel
    quest = re.match(r"scripts/quests/Q(\d+)_", name)
    if quest and int(quest[1]) in FIRST | SECOND | {60}:
        return rel
    return None


def sources(home, cid):
    """До нашей правки. Применяем только нужные файлы в том же порядке и тем же способом, что при сборке."""
    files = {}
    with zipfile.ZipFile(archive(home, cid)) as z:
        folder = archive(home, cid).stem.rsplit("_", 1)[0]
        base, = [p.removesuffix("build.xml") for p in z.namelist()
                 if p.endswith("/" + folder + "/build.xml") or p == folder + "/build.xml"]
        for path in z.namelist():
            if path.startswith(base) and not path.endswith("/"):
                key = component(path[len(base):])
                if key:
                    files[key] = z.read(path)
    for patch in sorted((ROOT / "patches" / cid).glob("*.patch")):
        if patch.name >= PATCH:
            break
        content = patch.read_bytes()
        if PREFIX.encode() not in content and b"PlayerClass.java" not in content:
            continue
        for change in parse_patch(content):
            key = component(change.path)
            if key:
                data = apply_file(files.get(key), change)
                if data is None:
                    files.pop(key, None)
                else:
                    files[key] = data
    return files


def text(data):
    return data.decode("utf-8-sig")


def requirements(files, tier):
    """Берём из таблицы охотников квесты и знаки. Номера доступных мастеров проверяем по самому датапаку."""
    root = ET.parse(QUESTS)
    quests = {}
    for node in root.iter("quest"):
        name = node.get("script")
        if node.get("tier") == str(tier) and f"scripts/quests/{name}/{name}.java" in files:
            quests[int(node.get("id"))] = name, int(node.get("mark"))
    expected = FIRST if tier == 1 else SECOND
    kamael = f"KamaelChange{tier}"
    if f"scripts/village_master/{kamael}/{kamael}.java" not in files:
        expected = expected - {62, 63, 64, 65, 66}
    goals = {}
    for node in root.iter("path"):
        if node.get("tier") == str(tier):
            nums = tuple(map(int, node.get("quests").split(",")))
            if quests.keys() >= set(nums):
                goals[int(node.get("class"))] = nums
    if quests.keys() != expected or set().union(*goals.values()) != expected:
        raise ValueError(f"Проверить набор квестов и доступных классов, ступень {tier}")
    return quests, goals


def player_classes(files):
    return {int(i): (name, race, parent) for name, i, race, parent in re.findall(
        r"(?m)^\s*(\w+)\((\d+), [^()\n]*?Race\.(\w+), (\w+)\)", text(files["PlayerClass.java"]))}


def handlers(files, classes, tier):
    """Для проверки нужны именно классы и категории этой хроники, включая цепочку наследования."""
    template = (HERE / "profession_hints/Transfers.java.in").read_text("utf-8")
    sources = {}
    for f, data in files.items():
        if re.fullmatch(rf"scripts/village_master/(\w+Change{tier})/\1\.java", f):
            name = Path(f).stem
            body = text(data)
            start = "public class " + name + " extends Script"
            sources[name] = body[body.index(start):].removeprefix("public ")
    init = "\n".join(f"{s}.main(args);" for s in sorted(sources))
    members = ",\n".join(f"{name}({ident}, Race.{race}, {parent})" for ident, (name, race, parent) in classes.items())
    used = set(re.findall(r"CategoryType\.(\w+)", "\n".join(sources.values())))
    cats = [node.get("name") + "(" + ",".join(i.text for i in node.findall("id")) + ")"
            for node in ET.fromstring(files["CategoryData.xml"]).iter("category") if node.get("name") in used]
    base = template.replace("// SIGNUP", init).replace("// PLAYER_CLASSES", members).replace("// CATEGORIES", ",\n".join(cats))
    # Для камаэлей скрипт спрашивает состояние квеста по имени Java-класса.
    quest_names = sorted(set(re.findall(r"(Q\d+_\w+)\.class\.getSimpleName", "\n".join(sources.values()))))
    return base + "\n".join([f"class {q} {{}}" for q in quest_names] + list(sources.values()))


def routes(files, java, tier=1):
    """От начальной кнопки NPC до реального setPlayerClass, отдельно на двух языках."""
    classes = player_classes(files)
    quests, goals = requirements(files, tier)
    # Все обычные знаки берутся как комплект. У камаэлей также проверяется окончание нужного квеста.
    scripts = [(quests[nums[-1]][0], ",".join(str(quests[q][1]) for q in nums), goal)
               for goal, nums in goals.items()]
    pages, actions = [], []
    buttons = re.compile(rf'<(?:a|button)\b[^>]*\baction="bypass (?:-h )?Script (\w+Change{tier})(?: ([^"]+))?"', re.I)
    for lang in ("en", "ru"):
        for path in files:
            match = re.fullmatch(r"html/villagemaster/(\d+)\.html?", path)
            dialog = re.fullmatch(rf"scripts/village_master/(\w+Change{tier})/([^/]+\.html?)", path)
            if not match and not dialog:
                continue
            raw = files.get(RU + path, files[path]) if lang == "ru" else files[path]
            links = buttons.findall(re.sub(r"<!--.*?-->", "", text(raw), flags=re.S))
            if dialog:
                pages.append((lang, dialog[1], dialog[2], [event for handler, event in links if handler == dialog[1] and event]))
            if match:
                for handler, event in links:
                    if event:
                        continue
                    for q, marks, goal in scripts:
                        actions.append((lang, handler, match[1], classes[goal][2], str(goal), q, marks))
    answers = collections.defaultdict(dict)
    with tempfile.TemporaryDirectory(prefix="l2hub_transfers_") as folder:
        check = Path(folder) / "Transfers.java"
        check.write_text(handlers(files, classes, tier), encoding="utf-8")
        lines = []
        for lang in ("en", "ru"):
            lines.extend("\t".join([s, "page", p, *links]) for language, s, p, links in pages if language == lang)
            lines.extend("\t".join([r[1], r[0], *r[2:]]) for r in actions if r[0] == lang)
        run = subprocess.run([str(java), "-Xmx192m", "-XX:ActiveProcessorCount=1", "-Dfile.encoding=UTF-8", str(check)],
                             input="\n".join(lines), encoding="utf-8", capture_output=True, timeout=120)
        if run.returncode:
            raise RuntimeError(run.stderr[-4000:])
        for line in run.stdout.splitlines():
            lang, npc, goal, route = line.split("\t")
            answers[lang, int(goal)][int(npc)] = route
    return answers


def endings(files, name, mark):
    """Выдача нужного знака вместе с успешным выходом. Обычный выход при отказе от квеста не подходит."""
    directory = f"scripts/quests/{name}/"
    source = re.sub(r"//[^\n]*|/\*.*?\*/", "", text(files[directory + name + ".java"]), flags=re.S)
    labels = {str(mark), *re.findall(r"\b(\w+)\s*=\s*" + str(mark) + r"\s*;", source)}
    awards = [m for m in re.finditer(r"\bgiveItems\(\w+,\s*(\w+),", source) if m[1] in labels]
    done = list(re.finditer(r"\bexitQuest\(\w+,\s*true\);", source))
    if not awards or len(awards) != len(done):
        raise ValueError(f"{name}: {len(awards)} выдач знака {mark}, завершений {len(done)}")
    pages = []
    for gift, end in zip(awards, done):
        if gift.start() >= end.start() or "exitQuest(" in source[gift.end():end.start()]:
            raise ValueError(f"{name}: проверить порядок выдачи знака")
        # В Interlude имя окна обычно ставят ДО вручения. В других хрониках часто после.
        start = source.rindex("{", 0, end.start())
        block = source[start:source.index("}", end.end())]
        answers = re.findall(r'(?:html(?:text)?\s*=|return)\s*(event|"[^"]+")', block, re.I)
        if len(answers) == 1 and answers[0] != "event":
            targets = [answers[0].strip('"')]
        else:
            # Один обработчик может обслуживать несколько кнопок, у ремесленника сразу пять.
            switches = re.findall(r'(?:\bcase\s+"[^"]+":\s*)+', source[:start])
            if not switches or len(answers) > 1 or (not answers and not re.search(
                    r"String html(?:text)?\s*=\s*event;", source[:start], re.I)):
                raise ValueError(f"{name}: не удалось определить страницу после выдачи {mark}")
            targets = re.findall(r'case\s+"([^"]+)":', switches[-1])
        for target in targets:
            if directory + target not in files:
                raise ValueError(f"{name}: нет {target}")
            pages.append(directory + target)
    return sorted(set(pages))


def constants(code):
    return {key: int(value) for key, value in re.findall(r"\bint\s+(\w+)\s*=\s*(\d+)\s*;", code)}


def challenger_spawn(files, script, page):
    """Ральдо появляется у двух разных убитых монстров. Нужен тот, после которого выдают знак."""
    code = text(files[f"scripts/quests/{script}/{script}.java"])
    values = constants(code)
    answer, _ = code.split("case RALDO:", 1)[1].split(f'"{Path(page).name}"', 1)
    stage = re.findall(r"\b(?:case\s+|cond\s*==\s*)(\d+)", answer)[-1]
    kills = code.split("onKill(", 1)[1]
    spawns = [values[mob] for mob, body in re.findall(r"case (\w+):(.*?)break;", kills, re.S)
              if "addSpawn(RALDO, npc," in body and f"setCond({stage}," in body]
    if len(spawns) != 1 or values["RALDO"] != int(Path(page).stem.split("-")[0]):
        raise ValueError(f"{script}: проверить место появления Ральдо")
    return spawns[0]


def shortcut(files, quests, goals, classes):
    """У Чёрного Торговца Маммона один ответ для всех комплектов. Возврат адены сюда не относится."""
    quest = "Q00060_GoodWorksReward"
    folder = f"scripts/quests/{quest}/"
    code = text(files[folder + quest + ".java"])
    marks = constants(code)
    expected = {(classes[goal][2], frozenset(quests[q][1] for q in nums)): goal
                for goal, nums in goals.items() if len(nums) == 3}
    buttons = {}
    pages = set()
    for reply, body in re.findall(r'case "(REPLY_\d+)":(.*?)break;', code, re.S):
        gifts = re.findall(r"giveItems\(player, (MARK_OF_\w+), 1\)", body)
        if not gifts:
            continue
        parent, = re.findall(r"player\.getPlayerClass\(\) == PlayerClass\.(\w+)", body)
        page, = re.findall(r'htmltext\s*=\s*"([^"]+)"', body)
        key = parent, frozenset(marks[g] for g in gifts)
        if len(gifts) != 3 or key not in expected or reply in buttons:
            raise ValueError(f"{quest} {reply}: проверить класс и набор знаков")
        buttons[reply] = expected.pop(key)
        pages.add(folder + page)
    if expected or len(pages) != 1 or len(buttons) != 31:
        raise ValueError(f"{quest}: проверить выдачу всех комплектов")
    page, = pages
    return page, buttons


def second_pages(files, quests, goals, classes):
    pages, origins = {}, {}
    for q, (name, mark) in quests.items():
        for rel in endings(files, name, mark):
            pages[rel] = sorted(goal for goal, nums in goals.items() if q in nums)
            origins[rel] = (challenger_spawn(files, name, rel) if q == 211 else int(Path(rel).stem.split("-")[0]))
    if 64 in quests:
        rel, buttons = shortcut(files, quests, goals, classes)
        pages[rel] = sorted(buttons.values())
        origins[rel] = int(Path(rel).stem.split("-")[0])
    return pages, origins


def towns(files):
    """Граница и высота именно города. Область возврата или телепорта может включать поле за стенами."""
    zones = ET.fromstring(files["zones/custom_town.xml"])
    return [(z.get("name"), z.get("shape"), [(int(p.get("X")), int(p.get("Y"))) for p in z.findall("node")],
             int(z.get("rad", 0)), int(z.get("minZ")), int(z.get("maxZ")))
            for z in zones.iter("zone") if z.get("type") == "TownZone"]


def positions(files, wanted):
    result = collections.defaultdict(set)
    for key, value in files.items():
        if key.startswith("spawns/") and key.endswith(".xml"):
            root = ET.fromstring(value)
            if root.get("enabled") == "false":
                continue
            for npc in root.iter("npc"):
                ident = int(npc.get("id"))
                if ident in wanted and npc.get("x") is not None:
                    result[ident].add(tuple(int(npc.get(k)) for k in "xyz"))
    return result


def people(files, wanted):
    return {int(n.get("id")): (n.get("title", ""), n.get("name")) for key, data in files.items()
            if key.startswith("stats/npcs/") and key.endswith(".xml")
            for n in ET.fromstring(data).iter("npc") if n.get("id") and int(n.get("id")) in wanted}


def translate(raw, tm):
    parts = []
    for is_text, block in ru_pages.parts_of(raw.decode("utf-8")):
        if not is_text:
            parts.append(block)
            continue
        key = ru_pages.norm(block)
        if key in tm:
            parts.append(tm[key])
            continue
        # Разночтения Interlude и High Five. Подбираем ровно имеющуюся реплику, а не ближайшее совпадение.
        lookup = (key.replace("seasons</font>. Take this bead", "seasons</font> Take this bead")
                  .replace("a high Recommendation", "a high recommendation")
                  .replace("the Temple of Shilen", "the Shilen Temple")
                  .replace("Dark Elven guild", "Dark Elf Guild").replace("Dark Elven Guild", "Dark Elf Guild"))
        if "collecting, craftmanship." in key:
            # В Interlude шестая гильдия названа, в High Five на её месте многоточие.
            old = tm[key.replace("collecting, craftmanship.", "collecting..")]
            if old.count("...") != 1:
                raise ValueError("Изменился перечень гильдий")
            parts.append(old.replace("...", ", " + tm["Craft Area"].lower() + "."))
        else:
            parts.append(tm[lookup])
    # В новых русских файлах не копируем концевые пробелы исходника из Interlude.
    return re.sub(r"[ \t]+(?=\r?\n)", "", "".join(parts)).encode("utf-8")


def short_name(zone):
    if zone == "Hunter Village":
        return "Hunters Village"
    return zone.removeprefix("Town of ").removesuffix(" Castle Town").removesuffix(" Village")


def labelled(raw, choices):
    """Сохраняем готовую подсказку, только если имя и город принадлежат одному подходящему мастеру."""
    line = re.sub(r"<[^>]*>", " ", text(raw))
    return any(all(re.search(r"\b" + re.escape(word) + r"\b", line, re.I) for word in (town, name))
               for _, _, town, _, name in choices)


def with_hint(raw, choices, tm, russian):
    # Вставку держим отдельным блоком, исходные реплики, теги и переводы строк не пересобираем.
    title = "Смена профессии с 20-го уровня" if russian else "Class transfer from level 20"
    lines = [title]
    separator = " — " if russian else " - "  # HtmCache проверяет ASCII вне data/lang.
    for _, _, town, rank, name in choices:
        master = f"{rank} {name}"
        if russian:
            town = tm[town]
            master = tm[master + ":"].removesuffix(":")
        lines.append(town + separator + master)
    return insert_hint(raw, lines)


def insert_hint(raw, lines):
    hint = '<br><font color="98D8FF">' + "<br1>".join(lines) + "</font>"
    at = raw.lower().rindex(b"</body>")
    eol = b"\r\n" if raw[:at].endswith(b"\r\n") else b"\n"
    return raw[:at] + hint.encode("utf-8") + eol + raw[at:]


def find_masters(files, paths, origins):
    masters = {npc for route in paths.values() for npc in route}
    wanted = masters | set(origins.values())
    pos = positions(files, wanted)
    stats = people(files, wanted)
    zones = towns(files)
    cities = {}
    for npc in sorted(wanted):
        if npc not in stats or not pos[npc]:
            raise ValueError(f"У NPC {npc} нет точки спавна или описания")
        if npc in masters:
            point, = pos[npc]
            matches = {short_name(z[0]) for z in zones if inside(z, *point)}
            if len(matches) == 1:  # Например, Ханарин стоит на острове, но вне деревни.
                cities[npc], = matches
    return pos, stats, cities


def candidates(paths, pos, stats, cities, points, goal):
    active = paths["en", goal].keys() & paths["ru", goal].keys() & cities.keys()
    # По прямой на карте, при равных расстояниях — по номеру NPC.
    choices = []
    for npc in active:
        target, = pos[npc]
        distance = sum(math.dist(p[:2], target[:2]) for p in points) / len(points)
        choices.append((distance, npc, cities[npc], *stats[npc]))
    if not choices:
        raise ValueError(f"Нет мастера в городе для класса {goal}")
    return sorted(choices)


def hints(files, paths, tm):
    changes, report = {}, {}
    quests, goals = requirements(files, 1)
    pages = {rel: goal for goal, (q,) in goals.items() for rel in endings(files, *quests[q])}
    origins = {rel: int(Path(rel).stem.split("-")[0]) for rel in pages}
    pos, stats, cities = find_masters(files, paths, origins)
    for rel, goal in sorted(pages.items()):
        origin, = pos[origins[rel]]
        choices = candidates(paths, pos, stats, cities, [origin], goal)
        needed = not labelled(files[rel], choices)
        report[rel] = (goal, needed, choices)
        if not needed:
            continue
        for ru, key in ((False, rel), (True, RU + rel)):
            raw = files[key] if key in files else translate(files[rel], tm)
            changes[key] = with_hint(raw, choices, tm, ru)
    return changes, report


def profession(name, tm, russian):
    # Названия как на кнопках Q60. Крушители Душ различаются полом и мастером.
    if name.endswith("_SOULBREAKER"):
        male = name.startswith("MALE_")
        if russian:
            return tm["Soul Breaker."].rstrip(".") + (" (мужчина)" if male else " (женщина)")
        return "Soul Breaker (male)" if male else "Soul Breaker (female)"
    value = name.replace("_", " ").title().replace("Swordsinger", "Sword Singer")
    if not russian:
        return value
    return tm[value] if value in tm else tm[value + "."].rstrip(".")


def second_lines(groups, classes, tm, russian, count):
    if russian:
        title = "Вторая профессия с 40-го уровня."
        if count == 3:
            title += " Нужны три знака."
    else:
        title = "Second class transfer from level 40."
        if count == 3:
            title += " All three marks required."
    lines = [title]
    sep = " — " if russian else " - "
    for (npc, city, rank, name), goals in groups.items():
        master = f"{rank} {name}"
        if russian:
            master = tm[master + ":"].removesuffix(":")
            city = tm[city]
        names = [profession(classes[goal][0], tm, russian) for goal in goals]
        lines.append(f"{city}, {master}{sep}" + ", ".join(names))
    return lines


def shared_city(options):
    """В Q60 выбираем город со всеми мастерами. Сравниваем средние расстояния по спавнам и профессиям."""
    common = set.intersection(*({row[2] for row in rows} for rows in options.values()))
    if not common:
        raise ValueError("В Q60 нет города со всеми мастерами")

    def cost(city):
        return sum(next(r[0] for r in rows if r[2] == city) for rows in options.values()), city

    return min(common, key=cost)


def second_hints(files, paths, tm):
    quests, goals = requirements(files, 2)
    classes = player_classes(files)
    pages, origins = second_pages(files, quests, goals, classes)
    pos, stats, cities = find_masters(files, paths, origins)
    changes, report = {}, {}
    # В двух диалогах у Interlude есть собственные строки, которых нет в High Five.
    memory = ru_pages.load_tm(HERE / "profession_hints/interlude.tsv") | tm
    for rel, targets in sorted(pages.items()):
        points = pos[origins[rel]]
        options = {goal: candidates(paths, pos, stats, cities, points, goal) for goal in targets}
        if "/Q00060_" in rel:
            city = shared_city(options)
            options = {goal: [r for r in rows if r[2] == city] for goal, rows in options.items()}
        elif len(points) != 1:
            raise ValueError(f"Несколько точек сдачи {rel}")
        groups = collections.defaultdict(list)
        for goal, rows in options.items():
            groups[rows[0][1:]].append(goal)
        report[rel] = dict(groups)
        count, = {len(goals[g]) for g in targets}
        for ru, key in ((False, rel), (True, RU + rel)):
            raw = files[key] if key in files else translate(files[rel], memory)
            changes[key] = insert_hint(raw, second_lines(groups, classes, tm, ru, count))
    return changes, report


def make_patch(files, changes, tier=1):
    purpose = "знак первой профессии" if tier == 1 else "знаки второй профессии"
    out = bytearray(f"Где обменять {purpose}. Сборка — tools/profession_hints.py.\n\n".encode("utf-8"))
    for key, data in sorted(changes.items()):
        name = (PREFIX + key).encode("ascii")
        out += b"diff --git a/" + name + b" b/" + name + b"\n"
        if key not in files:
            out += b"new file mode 100644\n"
        before = b"a/" + name if key in files else b"/dev/null"
        out += b"--- " + before + b"\n+++ b/" + name + b"\n"
        new = data.splitlines(True)
        if key in files:
            # Вставляем только строку перед </body>. Для контекста хватает самой закрывающей строки.
            old = files[key].splitlines(True)
            n = len(old)
            if new[:-2] != old[:-1] or new[-1] != old[-1] or not old[-1].lower().startswith(b"</body>"):
                raise ValueError(f"Изменилась разметка {key}")
            out += f"@@ -{n} +{n},2 @@\n".encode("ascii")
            lines = [b"+" + new[-2], b" " + new[-1]]
        else:
            out += f"@@ -0,0 +1,{len(new)} @@\n".encode("ascii")
            lines = [b"+" + line for line in new]
        for line in lines:
            out += line
            if not line.endswith(b"\n"):
                out += b"\n\\ No newline at end of file\n"
    return bytes(out)


def check_patch(files, changes, patch):
    """Проверяем и прямое наложение патча с репозитория, и возврат исходных байтов."""
    seen = set()
    for change in parse_patch(patch):
        key = change.path.removeprefix(PREFIX)
        if not change.path.startswith(PREFIX) or key not in changes or key in seen:
            raise ValueError(f"Посторонний или повторный файл {change.path}")
        new = apply_file(files.get(key), change)
        if new != changes[key] or apply_file(new, change, reverse=True) != files.get(key):
            raise ValueError(f"Не совпала подсказка или откат {key}")
        seen.add(key)
    if changes.keys() != seen:
        raise ValueError(f"Нет подсказок у {len(changes.keys() - seen)} страниц")


def local_home():
    servers = os.environ.get("L2HUB_TEST_SERVERS")
    return Path(servers).resolve().parent if servers else ROOT


def java_path(home):
    return Path(os.environ.get("JAVA_HOME") or home / "runtime/jdk-27") / "bin" / ("java.exe" if os.name == "nt" else "java")


def verify_pages(changes, glossary):
    import ru_pages_check as checker

    rep = checker.Report()
    pairs = collections.defaultdict(set)
    for rel, en in changes.items():
        if not rel.startswith(RU):
            checker.check_page(rel, en, changes[RU + rel], glossary, rep, pairs)
    if rep.errors:
        raise ValueError(rep.errors[:5])


def main():
    import ru_pages_check as checker

    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true", help="сверить диалоги с исходниками")
    mode.add_argument("--write", action="store_true", help="сформировать патчи")
    parser.add_argument("--home", type=Path, default=local_home(), help="папка с downloads и runtime")
    parser.add_argument("--chronicle", choices=CHRONICLES)
    args = parser.parse_args()
    tm = ru_pages.load_tm(HERE / "ru_pages/tm_ct26_highfive.tsv")
    glossary = checker.Glossary(checker.GLOSSARY)
    for cid in (args.chronicle,) if args.chronicle else CHRONICLES:
        files = sources(args.home, cid)
        for tier, filename, build in ((1, PATCH, hints), (2, SECOND_PATCH, second_hints)):
            changes, report = build(files, routes(files, java_path(args.home), tier), tm)
            verify_pages(changes, glossary)
            path = ROOT / "patches" / cid / filename
            if args.write:
                patch = make_patch(files, changes, tier)
                check_patch(files, changes, patch)
                path.write_bytes(patch)
            check_patch(files, changes, path.read_bytes() if path.exists() else b"")
            print(f"{cid} — ступень {tier}, финалов {len(report)}, с подсказкой {len(changes) // 2}, "
                  f"проверено страниц {len(changes)}")


if __name__ == "__main__":
    main()
