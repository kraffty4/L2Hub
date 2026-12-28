# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Данные настоящих квестов охотников High Five (docs/PHANTOMS.md, раздел 4.252).

Каждый квест до 20-го проходится от старта до награды на его же сценарии Mobius: сценарий собирается с малым миром (hunter_quests/world.txt), а разговор и выбор шага ведут
те же классы, что в игре (PhantomQuestTalk, PhantomRealQuestModel). Отсюда берётся всё: с какого уровня и кому он доступен, к кому идти, кого бить, где первая ссылка не та,
какая ссылка бросает квест. Не дошёл до награды, NPC не стоит в мире, дорога длиннее переходов пешки — квест в списке отказов с причиной, в игру не идёт.

    python -X utf8 tools/hunter_quests.py [--src servers/ct26_highfive/L2J_Mobius_CT_2.6_HighFive] [--out phantoms/ct26_highfive/dist/game/data/L2HubHunterQuests.xml] [--only 1,2] [--check] [--report]

--check — только сверить с готовым файлом (код 1, если вывод отличается); --report — таблица в консоль. Нужен JDK 21+: runtime/jdk-* или JAVA_HOME.
"""
import argparse
import math
import os
import pathlib
import re
import subprocess
import sys
import tempfile
from xml.sax.saxutils import quoteattr

ROOT = pathlib.Path(__file__).resolve().parent.parent
HERE = pathlib.Path(__file__).resolve().parent / 'hunter_quests'
MODULE = ROOT / 'phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom'
GAME = 'org/l2jmobius/gameserver/'
# Настоящие классы Mobius, которым мир не нужен.
REAL = ('mechanics/script/State', 'mechanics/script/QuestState', 'mechanics/script/QuestType', 'mechanics/script/QuestSound', 'entity/actor/enums/creature/Race',
        'entity/actor/enums/player/PlayerClass', 'entity/item/holders/ItemHolder', 'entity/item/holders/ItemChanceHolder')
TOP = 20
# Дальше этого по прямой пешка между NPC не ходит: сверх того это путешествие, а не дело в деревне.
LEG = 11000
# Не квесты новичка: профессии, снятие кармы, рыбацкие заряды, академия, бесконечный сбор для Рифта.
SKIP = {62: 'квест профессии', 118: 'нужны академия клана и спонсор', 123: 'нужны академия клана и спонсор', 422: 'снятие кармы', 364: 'исход случаен, награда — эхо-кристалл', 426: 'обмен для рыбаков', 634: 'сбор без конца и сдачи'}

# Квесты ради пета, старше остальных: кому, что заберёт, билет, пет и строка обмена у менеджера петов (PetManager.onBypassFeedback). Котёнок (43) никому не нужен.
PETS = {42: ('fighter', 291, 7583, 6648, 'exchange 2'), 44: ('mage', 168, 7585, 6650, 'exchange 1')}


def tool(name):
    roots = sorted((ROOT / 'runtime').glob('jdk-*'), reverse=True)
    if os.environ.get('JAVA_HOME'):
        roots.insert(0, pathlib.Path(os.environ['JAVA_HOME']))
    exe = name + ('.exe' if os.name == 'nt' else '')
    found = next((r / 'bin' / exe for r in roots if (r / 'bin' / exe).is_file()), None)
    if found is None:
        sys.exit('нужен JDK 21+: runtime/jdk-* или JAVA_HOME')
    return str(found)


def world(folder, src, module=('PhantomQuestTalk', 'PhantomRealQuestModel'), more=None):
    """Исходники малого мира, настоящие классы Mobius и классы модуля — в папку. Возвращает список файлов."""
    game = pathlib.Path(src) / 'java' / GAME
    files = {}
    for part in (HERE / 'world.txt').read_text(encoding='utf-8').split('\n//// ')[1:]:
        name, body = part.split('\n', 1)
        files[name.strip()] = body
    for name in REAL:
        files[GAME + name + '.java'] = (game / (name + '.java')).read_text(encoding='utf-8')
    # Экранных сообщений у Mobius мегабайт: нужны только имена, которые зовут сценарии.
    names = set()
    for f in (pathlib.Path(src) / 'dist/game/data/scripts/quests').glob('Q*/Q*.java'):
        names.update(re.findall(r'NpcStringId\.([A-Z][A-Z0-9_]+)', f.read_text(encoding='utf-8', errors='replace')))
    files[GAME + 'network/NpcStringId.java'] = 'package org.l2jmobius.gameserver.network;\npublic class NpcStringId\n{\n' + ''.join(f'\tpublic static final NpcStringId {n} = null;\n' for n in sorted(names)) + '}\n'
    for name in module:
        files[GAME + 'managers/phantom/' + name + '.java'] = (MODULE / (name + '.java')).read_text(encoding='utf-8')
    files.update(more or {})
    out = []
    for name, body in sorted(files.items()):
        f = pathlib.Path(folder) / name
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(body.encode('utf-8'))
        out.append(f)
    return out


def build(folder, files):
    classes = pathlib.Path(folder) / 'classes'
    classes.mkdir()
    r = subprocess.run([tool('javac'), '-proc:none', '-nowarn', '-encoding', 'UTF-8', '-d', str(classes), *map(str, files)], capture_output=True, encoding='utf-8', errors='replace')
    if r.returncode:
        raise RuntimeError(r.stderr)
    return classes


def candidates(scripts):
    """Квесты с порогом уровня до 20-го. Дальше решает сам сценарий."""
    out = []
    for d in sorted((scripts / 'quests').glob('Q*')):
        f = d / (d.name + '.java')
        if not f.is_file():
            continue
        text = f.read_text(encoding='utf-8', errors='replace')
        level = re.search(r'MIN_?L(?:EVEL|VL)\w*\s*=\s*(\d+)', text)
        number = int(d.name[1:6])
        if (level and int(level[1]) <= TOP and not 401 <= number <= 418) or number in PETS:
            out.append((number, d.name, text))
    return out


def spawns(data):
    """Где стоят NPC: номер — точки."""
    out = {}
    for f in sorted((data / 'spawns').rglob('*.xml')):
        for m in re.finditer(r'<npc\s+([^>]*)>', f.read_text(encoding='utf-8', errors='replace')):
            a = dict(re.findall(r'(\w+)="([^"]*)"', m[1]))
            if 'id' in a:
                out.setdefault(int(a['id']), []).append((int(a['x']), int(a['y'])) if 'x' in a else None)
    return out


def names(data):
    """Имена квестов и NPC для чтения человеком: заголовок html и имя NPC датапака."""
    npc = {}
    for f in sorted((data / 'stats/npcs').rglob('*.xml')):
        for m in re.finditer(r'<npc id="(\d+)"[^>]*?name="([^"]*)"', f.read_text(encoding='utf-8', errors='replace')):
            npc.setdefault(int(m[1]), m[2])
    return npc


def prices(data):
    """Чего вещь стоит пешке: снаряжение ей самой пригодится, остальное продаст за полцены."""
    out = {}
    for f in sorted((data / 'stats/items').rglob('*.xml')):
        for m in re.finditer(r'<item id="(\d+)" type="(\w+)".*?</item>', f.read_text(encoding='utf-8', errors='replace'), re.S):
            price = re.search(r'name="price" val="(\d+)"', m[0])
            if price:
                out[int(m[1])] = int(price[1]) // (1 if m[2] in ('Weapon', 'Armor') else 2)
    return out


def title(name):
    """Q00004_LongLiveThePaagrioLord → Long Live The Paagrio Lord."""
    words = re.sub(r'(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])', ' ', name.split('_', 1)[1]).split()
    return ' '.join(w.lower() if i and w in ('A', 'And', 'For', 'In', 'Of', 'On', 'The', 'To', 'With') else w for i, w in enumerate(words))


def leg(points, at):
    """Самый длинный переход между соседними NPC дороги."""
    longest = 0
    for a, b in zip(points, points[1:]):
        if a != b:
            longest = max(longest, min(math.dist(p, q) for p in at[a] for q in at[b]))
    return int(longest)


def shop(data, item, near, at):
    """Ближайший к NPC торговец с этой вещью."""
    best = None
    for f in sorted((data / 'buylists').rglob('*.xml')):
        text = f.read_text(encoding='utf-8', errors='replace')
        if re.search(rf'<item id="{item}"', text):
            for npc in map(int, re.findall(r'<npc>(\d+)</npc>', text)):
                for p in filter(None, at.get(npc, [])):
                    row = (math.dist(p, at[near][0]), npc)
                    best = row if best is None or row < best else best
    return best


def explore(src, chosen, at):
    data = pathlib.Path(src) / 'dist/game/data'
    with tempfile.TemporaryDirectory() as tmp:
        files = world(tmp, src, more={GAME + 'managers/phantom/Explore.java': (HERE / 'Explore.java').read_text(encoding='utf-8')})
        classes = build(tmp, files)
        cost = pathlib.Path(tmp) / 'prices.txt'
        # Билет для пешки дороже всего, что за него отдаёт.
        cost.write_text('\n'.join(f'{k} {v}' for k, v in sorted((prices(data) | {ticket: 10 ** 7 for _, _, ticket, _, _ in PETS.values()}).items())), encoding='utf-8')
        places = pathlib.Path(tmp) / 'places.txt'
        places.write_text('\n'.join(f'{n} {p[0]} {p[1]}' for n, all_ in sorted(at.items()) if 30000 <= n < 36000 for p in list(filter(None, all_))[:1]), encoding='utf-8')
        r = subprocess.run([tool('java'), '-Xmx1g', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-cp', str(classes), 'org.l2jmobius.gameserver.managers.phantom.Explore', str(classes), str(data / 'scripts'), str(cost), str(places), *chosen],
                           capture_output=True, encoding='utf-8', errors='replace')
    if r.returncode:
        raise RuntimeError(r.stderr)
    return {row[0]: dict(cell.split('=', 1) for cell in row[1:]) for row in (line.split('\t') for line in r.stdout.splitlines())}


def generate(src, only=None):
    """Возвращает текст файла и строки отчёта."""
    data = pathlib.Path(src) / 'dist/game/data'
    if not (data / 'scripts/quests').is_dir():
        sys.exit(f'нет исходников High Five: {src}')
    rows = [q for q in candidates(data / 'scripts') if not only or q[0] in only]
    at = spawns(data)
    found = explore(src, [name + (f'+{PETS[number][1]}' if number in PETS else '') for number, name, _ in rows if number not in SKIP], at)
    npcs = names(data)
    taken, refused, report = [], [], []
    for number, name, _ in rows:
        q = {'refused': SKIP[number]} if number in SKIP else found[name]
        why = q.get('refused')
        if not why:
            steps = [s.split(':') for s in q['steps'].split(';')]
            people = [int(s[1]) for s in steps if int(s[1])]
            mobs = sorted({int(m) for s in steps for m in s[2].split(',') if m})
            missing = [n for n in people if not any(at.get(n, []))]
            unmet = [s for s in steps if s[2] and not any(at.get(int(m)) for m in s[2].split(','))]
            far = 0 if missing else leg(people, at)
            if missing:
                why = 'не стоит в мире: ' + ', '.join(f'{n} {npcs.get(n, "")}'.strip() for n in sorted(set(missing)))
            elif unmet:
                why = 'нет в мире моба: ' + ', '.join(s[2] for s in unmet)
            elif far > LEG:
                why = f'между NPC {far}, пешком далеко'
        if why:
            refused.append(f'\t<refused id="{number}" script="{name}" why={quoteattr(why)}/>')
            report.append((number, name, None, why))
            continue
        attrs = f'id="{number}" script="{name}" name={quoteattr(title(name))} level="{q["level"]}"' + (f' top="{q["top"]}"' if q['top'] != '0' else '') + f' once="{q["once"]}" who="{q["who"]}" leg="{far}"'
        attrs += ''.join(f' {k}={quoteattr(q[k])}' for k in ('exits', 'costly') if q[k])
        if number in PETS:
            kind, needs, ticket, pet, change = PETS[number]
            attrs += f' for="{kind}" needs="{needs}" shop="{shop(data, needs, people[0], at)[1]}" ticket="{ticket}" pet="{pet}" change="{change}"'
        taken.append(f'\t<!-- {title(name)}: {q["exp"]} опыта, {q["adena"]} адены' + (f', вещи {q["items"]}' if q['items'] else '') + (f'; убийств {q["kills"]}' if mobs else '; одни разговоры') + (f'. Не всем: {q["lost"]}' if q['lost'] else '') + ' -->')
        taken.append(f'\t<quest {attrs}>')
        for state, npc, hunted, items, count, clear, pays, gives in steps:
            taken.append('\t\t<step at="' + state + '"' + (f' npc="{npc}"' + ''.join(f' {k}="{v}"' for k, v in (('clear', clear), ('items', items or '0'), ('pays', pays), ('gives', gives)) if v != '0') if npc != '0' else f' mobs="{hunted}"' + (f' items="{items}" count="{count}"' if count != '0' else '')) + '/>' + (f' <!-- {npcs[int(npc)]} -->' if int(npc) in npcs else ''))
        for pick in filter(None, q['picks'].split(';')):
            page, event = pick.split('>')
            taken.append(f'\t\t<pick page="{page}" event="{event}"/>')
        taken.append('\t</quest>')
        report.append((number, name, q | {'leg': far, 'mobs': mobs}, None))
    text = '\n'.join(['<?xml version="1.0" encoding="UTF-8"?>',
                      '<!-- L2Hub: настоящие квесты охотников до 20-го (docs/PHANTOMS.md, раздел 4.252). Пишет tools/hunter_quests.py: каждый квест пройден от старта до награды на сценарии Mobius. Руками не править. -->',
                      '<!-- quest: level — с какого уровня даёт сценарий, top — до какого, who — базовые классы, leg — самый длинный переход между NPC, exits — ссылки, которые бросают квест, costly — забирают вещи. for, needs, shop, ticket, pet, change — квест ради пета: магу или воину, что купить и у кого, билет, пет и обмен у менеджера петов. -->',
                      '<!-- step: at — состояние перед шагом (cond/memoState и предметы квеста в сумке), npc — с кем говорить, mobs — кого бить, пока не наберёт count предметов items (вместе) или квест не сдвинется сам. clear — доказано, что исход у разговора один, какая бы добыча из items ни была в сумке: для героя, у которого есть хозяин; pays — просят адены, gives — забирают вещь не из квестовых. -->',
                      '<!-- pick: на этой странице нужна не первая ссылка. refused: в игру не идёт, причина. -->', '<list>', *taken, *refused, '</list>']) + '\n'
    return text, report


def roads(server, only=None, old=False):
    """Все переходы квестов на настоящей геодате по шестнадцать пешек. Возвращает строки «квест, откуда, куда, дошли, из скольких, самая длинная дорога, худшее время в мс, чем кончилось у остальных»."""
    import shutil
    import xml.etree.ElementTree as ET
    sys.path.insert(0, str(HERE.parent))
    import geo_paths
    server = pathlib.Path(server)
    data = server / 'game/data'
    at = {}
    for f in sorted((data / 'spawns').rglob('*.xml')):
        for m in re.finditer(r'<npc\s+([^>]*)>', f.read_text(encoding='utf-8', errors='replace')):
            a = dict(re.findall(r'(\w+)="([^"]*)"', m[1]))
            if 'x' in a:
                at.setdefault(int(a['id']), tuple(int(a[k]) for k in 'xyz'))
    towns, arrive = {}, {}
    for f in (data / 'mapregion').glob('*.xml'):
        for r in ET.parse(f).getroot().iter('region'):
            towns.update({(int(m.get('X')), int(m.get('Y'))): r.get('name') for m in r.iter('map')})
            arrive[r.get('name')] = [tuple(int(p.get(k)) for k in 'XYZ') for p in r.iter('respawnPoint') if not (p.get('isChaotic') or p.get('isOther') or p.get('isBanish'))]
    # Пешка идёт по всему квесту: из города к первому NPC, от того места, где встала, к следующему. После охоты — снова из города.
    walks = []
    for q in ET.parse(ROOT / 'phantoms/ct26_highfive/dist/game/data/L2HubHunterQuests.xml').getroot().iter('quest'):
        number = int(q.get('id'))
        if only and number not in only:
            continue
        people = [int(q.get('shop') or 0)] * bool(q.get('shop')) + [int(s.get('npc') or 0) for s in q.iter('step')]
        town = arrive[towns[(at[people[0]][0] >> 15) + 20, (at[people[0]][1] >> 15) + 18]]
        for part in ' '.join(map(str, people)).split(' 0'):
            walks.append((number, [n for n, before in zip(map(int, part.split()), [0, *map(int, part.split())]) if n != before], town))
    tiles = {geo_paths.region(p[0] + dx, p[1] + dy) for _, people, town in walks for p in [*town, *(at[n] for n in people)] for dx in (-3000, 3000) for dy in (-3000, 3000)}
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        (tmp / 'geo').mkdir()
        for name in sorted(tiles):
            if (data / 'geodata' / f'{name}.l2j').is_file():
                shutil.copyfile(data / 'geodata' / f'{name}.l2j', tmp / 'geo' / f'{name}.l2j')
        (tmp / 'doors.txt').write_text('\n'.join(geo_paths.read_doors(data / 'Doors.xml')), encoding='ascii')
        sep = ';' if os.name == 'nt' else ':'
        libs = str(server / 'libs/*')
        core = ROOT / 'phantoms/core/java' / GAME / 'managers/phantom'
        r = subprocess.run([tool('javac'), '-proc:none', '-nowarn', '-encoding', 'UTF-8', '-cp', libs, '-d', str(tmp / 'classes'), str(HERE / 'Roads.java'), str(MODULE / 'PhantomQuestRoad.java'), str(core / 'PhantomPath.java'),
                            str(HERE.parent / 'geo_paths/DoorData.java'), str(HERE.parent / 'geo_paths/FenceData.java')], capture_output=True, encoding='utf-8', errors='replace')
        if r.returncode:
            raise RuntimeError(r.stderr)
        spell = lambda p: ' '.join(map(str, p))
        lines = [f'{i} {who * 7 + i} {",".join(":".join(map(str, p)) for p in town)} {spell(town[who % len(town)])} {" ".join(spell(at[n]) for n in people)}' for i, (_, people, town) in enumerate(walks) for who in range(16)]
        r = subprocess.run([tool('java'), '-XX:ActiveProcessorCount=1', '-Xmx1g', '-cp', f'{tmp / "classes"}{sep}{libs}', 'org.l2jmobius.gameserver.managers.phantom.Roads', str(tmp / 'geo'), str(tmp / 'doors.txt'), *(['old'] if old else [])],
                           input='\n'.join(lines).encode(), capture_output=True)
        if r.returncode:
            raise RuntimeError(r.stderr.decode('utf-8', 'replace')[-3000:])
        found = {}
        for row in r.stdout.decode('utf-8').splitlines():
            if re.match(r'\d+;\d+;[A-Z]', row):
                walk, leg_, *rest = row.split(';')
                found.setdefault((int(walk), int(leg_)), []).append(rest)
    out = []
    for i, (number, people, _) in enumerate(walks):
        for n, (a, b) in enumerate(zip(['город', *people], people)):
            rows = found[i, n]
            out.append((number, a, b, sum(x[0] == 'OK' for x in rows), len(rows), max(int(x[1]) for x in rows), max(int(x[3]) for x in rows), sorted({f'{x[0]} {x[4]}' for x in rows if x[0] != 'OK'})[:3]))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--src', default=str(ROOT / 'servers/ct26_highfive/L2J_Mobius_CT_2.6_HighFive'))
    ap.add_argument('--out', default=str(ROOT / 'phantoms/ct26_highfive/dist/game/data/L2HubHunterQuests.xml'))
    ap.add_argument('--only', default='')
    ap.add_argument('--check', action='store_true')
    ap.add_argument('--report', action='store_true')
    ap.add_argument('--roads', metavar='СЕРВЕР', help='папка собранного сервера High Five (libs, game/data с геодатой): пройти все дороги к NPC')
    ap.add_argument('--old', action='store_true', help='с --roads: прежний поиск, прямо к точке NPC')
    a = ap.parse_args()
    if a.roads:
        bad = 0
        for quest, start, npc, done, tries, length, ms, why in roads(a.roads, {int(x) for x in a.only.split(',') if x}, a.old):
            bad += done < tries
            print(f'Q{quest}: {start} -> {npc}: {done}/{tries}, до {length}, {ms} мс {" ".join(why)}')
        sys.exit(1 if bad else 0)
    text, report = generate(a.src, {int(x) for x in a.only.split(',') if x})
    if a.report:
        for number, name, q, why in report:
            print(f'Q{number} {title(name)}: ' + (f'ОТКАЗ: {why}' if why else f'{q["level"]}+ {q["who"]}, {"один раз" if q["once"] == "true" else "повторяемый"}, шагов {q["steps"].count(";") + 1}, убийств {q["kills"]}, переход {q["leg"]}; {q["exp"]} опыта, {q["adena"]} адены, {q["items"]}'
                                                     + (f'; выход {q["exits"]}' if q['exits'] else '') + (f'; выбор {q["picks"]}' if q['picks'] else '') + (f'; {q["lost"]}' if q['lost'] else '')))
    target = pathlib.Path(a.out)
    if a.check:
        same = target.is_file() and target.read_bytes() == text.encode('utf-8')
        print('совпадает' if same else 'ОТЛИЧАЕТСЯ', target)
        sys.exit(0 if same else 1)
    if a.only:
        print(text)
        return
    target.write_bytes(text.encode('utf-8'))
    print(f'{text.count("<quest ")} квестов, {text.count("<refused ")} отказов -> {target}')


if __name__ == '__main__':
    main()
