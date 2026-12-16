"""Сверка классовых деревьев, типов умений и прежних комплектов на Essence 542."""

import argparse
import json
import re
from pathlib import Path
from xml.etree import ElementTree as ET

from tools.fake_players import Data, tier_index


ROOT = Path(__file__).resolve().parents[1]
PILOT_SKILLS = {
    90: (28, 18, 45244),
    97: (1027, 1218, 1028, 1085),
    98: (1085, 1356),
    105: (1506, 1355),
    112: (1428, 1539, 1357, 45534),
    116: (1251, 45463),
    263: (89143,),
}
EXTRA_SKILLS = {
    100: (89021, 89023, 89015),
    107: (89024, 89025),
    113: (176, 260, 362, 45413, 45414, 45416, 45417),
    115: (45446, 1305),
}
FOCUS_CATEGORIES = {
    "combat": (260, 362, 1028, 45416, 45417, 45534, 89015, 89143),
    "buff": (176, 1085, 1251, 1355, 1356, 1357, 45244, 45413, 45414, 45446, 45447, 89021, 89023, 89024, 89025),
    "debuff": (18, 28, 260, 362, 1539, 45244, 45417, 45534),
    "recovery": (1027, 1218, 1305, 1428, 1506, 45463, 45551),
}
DIRECT_DAMAGE = {
    "AdditionalPhysicalDamage", "AreaDamage", "DamageByAttack", "DeathLink", "EnergyDamage", "HpDrain",
    "MagicalDamage", "MagicalDamageByAbnormal", "MagicalDamageByAbnormalSlot", "MagicalDamageMp",
    "MagicalDamageRange", "MagicalSoulDamage", "PhysicalDamage", "PhysicalDamageByTargets",
    "PhysicalDamageHpLink", "PhysicalDamageMute", "PhysicalSoulDamage", "RealDamage", "RearDamage",
}
RECOVERY_EFFECTS = {
    "CpHealOverTime", "CpHealPercent", "Heal", "HealOverTime", "HealPercent", "HpCpHeal",
    "ManaHeal", "ManaHealByLevel", "ManaHealOverTime", "ManaHealPercent", "Resurrection",
}
EFFECT_SECTIONS = ("effects", "startEffects", "finishEffects")
SKILL_CATEGORIES = (*FOCUS_CATEGORIES, "passive", "otherActive")
LEGACY_STARTING_RACES = {
    0: "HUMAN", 10: "HUMAN", 18: "ELF", 25: "ELF", 31: "DARK_ELF",
    38: "DARK_ELF", 44: "ORC", 49: "ORC", 53: "DWARF", 123: "KAMAEL", 124: "KAMAEL",
}
SLOTS = {
    "rhand": {"rhand", "lrhand"},
    "lhand": {"lhand"},
    "head": {"head"},
    "chest": {"chest", "fullarmor", "onepiece"},
    "legs": {"legs"},
    "gloves": {"gloves"},
    "feet": {"feet"},
    "shots": set(),
}
JEWELRY = ("neck", "lear", "rear", "lfinger", "rfinger")
FOCUS_FIELDS = {
    "operateType", "targetType", "affectScope", "affectObject", "affectRange", "affectLimit",
    "castRange", "hitTime", "reuseDelay", "mpConsume", "mpInitialConsume", "hpConsume",
    "itemConsumeId", "itemConsumeCount", "abnormalTime", "abnormalType", "isDebuff",
}


def sources(data, folder, pattern="*.xml"):
    for path in sorted((data / folder).glob(pattern)):
        yield path.relative_to(data).as_posix(), ET.parse(path).getroot()


def xml_node(node):
    """Сохранить параметры, в том числе диапазоны уровней и вложенные ссылки."""
    result = {"tag": node.tag, **node.attrib}
    if node.text and node.text.strip():
        result["text"] = node.text.strip()
    if len(node):
        result["children"] = [xml_node(child) for child in node]
    return result


def tree_rows(tree):
    return [
        {
            "skillId": int(skill.attrib["skillId"]),
            "skillLevel": int(skill.attrib["skillLevel"]),
            "getLevel": int(skill.get("getLevel", "1")),
            "attributes": {k: v for k, v in skill.attrib.items() if k not in ("skillId", "skillLevel", "getLevel")},
            "requirements": [xml_node(child) for child in skill],
        }
        for skill in tree.findall("skill")
    ]


def read_trees(data):
    classes, others = {}, []
    for source, root in sources(data, "stats/players/skillTrees", "**/*.xml"):
        for tree in root.findall("skillTree"):
            record = {"source": source, "skills": tree_rows(tree)}
            if tree.get("type") == "classSkillTree":
                class_id = int(tree.attrib["classId"])
                if class_id in classes:
                    raise ValueError(f"{source}: повторное дерево класса {class_id}")
                classes[class_id] = {"parent": int(tree.get("parentClassId", "-1")), **record}
            else:
                others.append({"attributes": tree.attrib, **record})
    return classes, others


def ancestors(trees, class_id):
    chain = []
    while class_id != -1:
        if class_id in chain or class_id not in trees:
            raise ValueError(f"Цикл или отсутствующий класс {class_id} в цепочке {chain}")
        chain.append(class_id)
        class_id = trees[class_id]["parent"]
    return chain[::-1]


def read_skills(data):
    skills = {}
    for folder in ("stats/skills", "stats/skills/custom"):
        for source, root in sources(data, folder):
            for skill in root.findall("skill"):
                skills.setdefault(int(skill.attrib["id"]), []).append((source, skill))
    return skills


def skill_definitions(skills, learned_ids, focus_ids):
    definitions = {}
    for skill_id, variants in skills.items():
        if skill_id not in learned_ids and skill_id not in focus_ids:
            continue
        for source, skill in variants:
            entry = {
                "source": source,
                "attributes": skill.attrib,
                "fromLevel": int(skill.get("fromLevel", "1")),
                "toLevel": int(skill.get("toLevel", "0")),
            }
            if skill_id in focus_ids:
                entry["parameters"] = [xml_node(child) for child in skill]
                entry["fields"] = {
                    child.tag: child.text.strip()
                    for child in skill if child.tag in FOCUS_FIELDS and not len(child) and child.text
                }
            definitions.setdefault(skill_id, []).append(entry)
    return definitions


def is_positive_amount(effect):
    amount = effect.find("amount")
    return amount is not None and any(float(value) > 0 for value in re.findall(r"-?\d+(?:\.\d+)?", " ".join(amount.itertext())))


def categorize_skills(skills, learned_ids):
    """Включить эффекты прямых CallSkill. Условные триггеры остаются у исходной способности."""
    categories, calls = {}, {}
    for skill_id, variants in skills.items():
        kinds, references = set(), set()
        for _, skill in variants:
            operation = skill.findtext("operateType", "").strip()
            if operation == "P":
                kinds.add("passive")
                continue
            effects = [effect for section in EFFECT_SECTIONS for effect in skill.findall(f"./{section}/effect")]
            names = {effect.get("name") for effect in effects}
            debuff = skill.findtext("isDebuff", "").strip().lower() == "true"
            hostile_target = skill.findtext("targetType", "").strip() in {"ENEMY", "ENEMY_ONLY"}
            hostile_scope = skill.findtext("affectObject", "").strip() in {"NOT_FRIEND", "UNDEAD"}
            deals_damage = not names.isdisjoint(DIRECT_DAMAGE)
            if deals_damage:
                kinds.add("combat")
            if debuff:
                kinds.add("debuff")
            if not (hostile_target or hostile_scope or debuff):
                if not names.isdisjoint(RECOVERY_EFFECTS) or any(
                        effect.get("name") in {"Hp", "Cp", "Mp"} and is_positive_amount(effect) for effect in effects):
                    kinds.add("recovery")
                transform = skill.findtext("abnormalType", "").strip() in {"CHANGEBODY", "TRANSFORM"}
                if not (deals_damage or transform) and (skill.find("abnormalTime") is not None or operation == "T"):
                    kinds.add("buff")
            for effect in (*effects, *skill.findall("./selfEffects/effect")):
                if effect.get("name") == "CallSkill" and (called := effect.find("skillId")) is not None:
                    references.update(map(int, re.findall(r"\d+", " ".join(called.itertext()))))
        categories[skill_id] = kinds
        calls[skill_id] = references

    result = {}
    for skill_id in sorted(learned_ids):
        kinds = categories.get(skill_id, set()).copy()
        visited = {skill_id}
        pending = list(calls.get(skill_id, ()))
        while pending:
            called = pending.pop()
            if called in visited:
                continue
            visited.add(called)
            kinds.update(categories.get(called, set()) - {"passive"})
            pending.extend(calls.get(called, ()))
        result[skill_id] = [category for category in SKILL_CATEGORIES if category in kinds] or ["otherActive"]
    return result


def effect_replacements(skills):
    replacements = {}
    for skill_id, variants in skills.items():
        for source, skill in variants:
            operation = skill.findtext("operateType", "").strip()
            for section in (*EFFECT_SECTIONS, "selfEffects"):
                for effect in skill.findall(f"./{section}/effect[@name='ReplaceSkillBySkill']"):
                    replacements.setdefault(skill_id, []).append({
                        "source": source, "operateType": operation, "effectScope": section, "effect": xml_node(effect),
                    })
    return replacements


def skill_enchant_rules(data, skills):
    """Различать разрешение заточки и реально заданные подуровни конкретного уровня умения."""
    config = ET.parse(data / "SkillEnchantData.xml").getroot()
    rules = {}
    for row in config.findall("./skills/skill"):
        skill_id = int(row.attrib["id"])
        max_enchant = int(row.attrib["maxEnchantLevel"])
        levels = {}
        names = []
        for _, skill in skills.get(skill_id, ()):
            names.append(skill.attrib["name"])
            min_level = int(skill.get("fromLevel", "1"))
            max_level = int(skill.attrib["toLevel"])
            for node in skill.iter():
                first_sub = int(node.get("fromSubLevel", "0"))
                if first_sub <= 0:
                    continue
                last_sub = int(node.get("toSubLevel", first_sub))
                first_level = int(node.get("fromLevel", min_level))
                last_level = int(node.get("toLevel", max_level))
                for level in range(first_level, last_level + 1):
                    levels.setdefault(level, set()).update(range(first_sub, last_sub + 1))
        rules[skill_id] = {
            "names": list(dict.fromkeys(names)),
            "stars": int(row.attrib["starLevel"]),
            "maxEnchant": max_enchant,
            "subLevelsByBaseLevel": {level: sorted(sublevels) for level, sublevels in sorted(levels.items())},
        }
    return rules


def buff_durations(variants):
    seconds = set()
    for _, skill in variants:
        node = skill.find("abnormalTime")
        if node is None:
            continue
        for value in (node.text, *(child.text for child in node)):
            if value and re.fullmatch(r"-?\d+", value.strip()):
                seconds.add(int(value))
    return sorted(seconds)


def missing_pairs(rows, definitions):
    pairs = {(row["skillId"], row["skillLevel"]) for row in rows}
    return sorted(
        (skill_id, level) for skill_id, level in pairs
        if not any(d["fromLevel"] <= level <= d["toLevel"] for d in definitions.get(skill_id, ()))
    )


def inspect_slot(game, slot, item_id, who):
    item = game.items.get(item_id)
    if item is None:
        return {"id": item_id, "issues": ["нет шаблона предмета"]}
    issues = []
    if slot == "shots":
        if item.get("etcitem_type") != "SOULSHOT":
            issues.append("не заряд души или духа")
    elif item.get("bodypart") not in SLOTS[slot]:
        issues.append("несовместимый слот")
    if not game.wearable(item_id, who):
        issues.append("условие надевания не выполнено или требует ручной проверки")
    if item.get("time", "0") not in ("0", "-1") or "time-limited" in item["name"].lower():
        issues.append("временный предмет")
    return {
        "id": item_id, "name": item["name"], "bodypart": item.get("bodypart"),
        "grade": item.get("crystal_type"), "weaponType": item.get("weapon_type"), "issues": issues,
    }


def legacy_gear(game):
    """Выгрузить существующие шаблоны, включая кандидатов из охотников."""
    result = {}
    for phantom in ET.parse(game.data / "L2HubPhantoms.xml").getroot().findall("phantom"):
        chain = [int(cid) for cid in phantom.attrib["classes"].split(",")]
        female = phantom.get("female") == "true"
        race = LEGACY_STARTING_RACES[chain[0]]
        sets = []
        for gear in phantom.findall("gear"):
            level = int(gear.attrib["minLevel"])
            who = {"level": level, "cls": chain[min(tier_index(level), len(chain) - 1)],
                   "race": race, "sex": "F" if female else "M"}
            slots = {slot: inspect_slot(game, slot, int(gear.attrib[slot]), who) for slot in SLOTS if slot in gear.attrib}
            missing = {slot: "слот не задан в исходном комплекте" for slot in (*SLOTS, *JEWELRY) if slot not in slots}
            if slots.get("rhand", {}).get("bodypart") == "lrhand":
                if "lhand" in slots:
                    slots["lhand"]["issues"].append("левая рука занята двуручным оружием")
                else:
                    missing["lhand"] = "занята двуручным оружием"
            if slots.get("chest", {}).get("bodypart") in {"fullarmor", "onepiece"}:
                if "legs" in slots:
                    slots["legs"]["issues"].append("ноги заняты цельной бронёй")
                else:
                    missing["legs"] = "заняты цельной бронёй"
            sets.append({"level": level, "classId": who["cls"], "slots": slots, "empty": missing})
        result.setdefault(chain[-1], []).append({
            "name": phantom.attrib["name"],
            "kind": phantom.get("kind", "companion"),
            "role": phantom.attrib["role"],
            "appearance": {attr: phantom.attrib[attr] for attr in ("female", "face", "hairStyle", "hairColor")},
            "sets": sets,
        })
    return result


def audit(data, revision):
    classes, other_trees = read_trees(data)
    parents = {tree["parent"] for tree in classes.values()}
    focus = PILOT_SKILLS | EXTRA_SKILLS
    categorized = {skill_id for group in FOCUS_CATEGORIES.values() for skill_id in group}
    selected = {skill_id for ids in focus.values() for skill_id in ids}
    if not selected <= categorized:
        raise ValueError(f"Нет категории у проверяемых умений {sorted(selected - categorized)}")
    learned_ids = {row["skillId"] for tree in (*classes.values(), *other_trees) for row in tree["skills"]}
    skills = read_skills(data)
    definitions = skill_definitions(skills, learned_ids, categorized)
    classifications = categorize_skills(skills, learned_ids | categorized)
    replacements = effect_replacements(skills)
    enchant_rules = skill_enchant_rules(data, skills)
    durations = {sid: buff_durations(skills.get(sid, ())) for sid, categories in classifications.items() if "buff" in categories}
    game = Data(data)
    gear = legacy_gear(game)
    branches = {}
    for class_id in sorted(classes.keys() - parents):
        chain = ancestors(classes, class_id)
        rows = [dict(row, classId=cid) for cid in chain for row in classes[cid]["skills"]]
        skill_ids = sorted({row["skillId"] for row in rows})
        branch = {
            "name": game.classes[class_id][0],
            "chain": chain,
            "pilot": class_id in PILOT_SKILLS,
            "status": "ожидает игрового прогона",
            "learningRows": len(rows),
            "distinctSkills": len(skill_ids),
            "skillsByCategory": {
                category: [sid for sid in skill_ids if category in classifications[sid]]
                for category in SKILL_CATEGORIES
            },
            "effectSkillReplacements": {sid: replacements[sid] for sid in skill_ids if sid in replacements},
            "learningReplacements": [row for row in rows if any(r["tag"] == "removeSkill" for r in row["requirements"])],
            "enchantSkillIds": [sid for sid in skill_ids if sid in enchant_rules],
            "routineBuffCandidates": [sid for sid in skill_ids if 1200 in durations.get(sid, ())],
            "situationalBuffCandidates": [sid for sid in skill_ids if any(0 < seconds < 1200 for seconds in durations.get(sid, ()))],
            "missingSkillLevels": missing_pairs(rows, definitions),
            "gearCandidates": gear.get(class_id, []),
        }
        if class_id in focus:
            branch["focusByCategory"] = {
                category: [sid for sid in focus[class_id] if sid in ids]
                for category, ids in FOCUS_CATEGORIES.items()
            }
            branch["focusLearning"] = {
                sid: [row for row in rows if row["skillId"] == sid]
                for sid in focus[class_id]
            }
        branches[class_id] = branch
    pin = json.loads((ROOT / "launcher/l2hub/mobius_pins.json").read_text(encoding="utf-8"))["chronicles"]["ess_crow"]
    return {
        "formatVersion": 3,
        "chronicle": "ess_crow",
        "protocol": 542,
        "expectedMobiusPin": pin["commit"],
        "l2hubRevision": revision,
        "focusCategories": FOCUS_CATEGORIES,
        "enchantRules": enchant_rules,
        "buffBaseDurationSeconds": durations,
        "classes": classes,
        "otherTrees": other_trees,
        "otherTreeMissingSkillLevels": missing_pairs(
            (row for tree in other_trees for row in tree["skills"]), definitions
        ),
        "branches": branches,
        "skillDefinitions": definitions,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path, help="dist/game/data собранной Essence 542")
    parser.add_argument("--revision", required=True, help="ревизия L2Hub, с которой собран датапак")
    parser.add_argument("--output", required=True, type=Path, help="локальный путь для отчёта JSON")
    args = parser.parse_args()
    report = audit(args.data, args.revision)
    with args.output.open("x", encoding="utf-8", newline="\n") as out:
        json.dump(report, out, ensure_ascii=False, indent=2)
        out.write("\n")
    print(f"Деревьев: {len(report['classes'])}, конечных веток: {len(report['branches'])}. Отчёт: {args.output}")


if __name__ == "__main__":
    main()
