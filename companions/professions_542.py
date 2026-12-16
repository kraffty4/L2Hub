"""Подготовить шаблоны напарников по профессии из датапака Essence 542."""

import argparse
from pathlib import Path
from xml.etree import ElementTree as ET

from companions.audit_542 import ancestors, read_trees
from tools.fake_players import Data, GRADE_LEVELS, KITS, SKIP_WEAPON_WORDS, tier_index


# Подпись в меню, комплект, при необходимости особая роль.
PROFESSIONS = {
    88: ("Дуэлист", "dual"),
    89: ("Полководец", "pole"),
    90: ("Рыцарь Феникса", "tank", "TANK"),
    91: ("Рыцарь Ада", "tank", "TANK"),
    92: ("Снайпер", "bow"),
    93: ("Авантюрист", "dagger"),
    94: ("Архимаг", "mage"),
    95: ("Пожиратель Душ", "mage"),
    96: ("Чернокнижник", "mage"),
    97: ("Кардинал", "healer", "HEALER"),
    98: ("Апостол", "mage", "BUFFER"),
    99: ("Храмовник Евы", "tank", "TANK"),
    100: ("Виртуоз", "tank"),
    101: ("Странник Ветра", "dagger"),
    102: ("Страж Лунного Света", "bow"),
    103: ("Магистр Магии", "mage"),
    104: ("Мастер Стихий", "mage"),
    105: ("Жрец Евы", "healer", "HEALER"),
    106: ("Храмовник Шилен", "tank", "TANK"),
    107: ("Призрачный Танцор", "dual"),
    108: ("Призрачный Охотник", "dagger"),
    109: ("Страж Теней", "bow"),
    110: ("Повелитель Бури", "mage"),
    111: ("Владыка Теней", "mage"),
    112: ("Жрец Шилен", "healer", "HEALER"),
    113: ("Титан", "bigsword"),
    114: ("Аватар", "fist"),
    115: ("Деспот", "mage", "BUFFER"),
    116: ("Глас Судьбы", "mage", "BUFFER"),
    117: ("Кладоискатель", "pole"),
    118: ("Мастер", "blunt"),
    131: ("Каратель", "ancient"),
    134: ("Диверсант", "bow"),
    195: ("Инквизитор", "rapier"),
    199: ("Рыцарь Смерти", "sword"),
    203: ("Рыцарь Смерти", "sword"),
    207: ("Рыцарь Смерти", "sword"),
    211: ("Мастер Стрельбы", "pistols"),
    220: ("Всадник Авангарда", "pole"),
    224: ("Ассасин", "dagger"),
    228: ("Ассасин", "dagger"),
    239: ("Повелитель Стихий", "mage"),
    243: ("Божественный Храмовник", "tank", "TANK"),
    250: ("Варг", "fist"),
    254: ("Кровавая Роза", "dagger"),
    263: ("Самурай", "sword"),
}
RACES = {
    0: "HUMAN", 10: "HUMAN", 18: "ELF", 25: "ELF", 31: "DARK_ELF", 38: "DARK_ELF",
    44: "ORC", 49: "ORC", 53: "DWARF", 192: "KAMAEL", 196: "HUMAN", 200: "ELF",
    204: "DARK_ELF", 208: "SYLPH", 217: "ORC", 221: "HUMAN", 225: "DARK_ELF",
    236: "HIGH_ELF", 240: "HIGH_ELF", 247: "HUMAN", 251: "DARK_ELF", 260: "KAMAEL",
}
FEMALE_STARTS = {225, 236, 251}
SPECIAL_GROUPS = {96: "SUMMONER", 100: "BARD", 104: "SUMMONER", 107: "BARD", 111: "SUMMONER"}
KIT_GROUPS = {"bow": "RANGED", "pistols": "RANGED", "dagger": "ROGUE", "mage": "MAGE"}
GRADES = tuple((grade, level) for grade, level in GRADE_LEVELS if grade in ("NONE", "D", "C", "B", "A"))
ARMOR_SLOTS = ("head", "chest", "legs", "gloves", "feet")
JEWELRY_SLOTS = {"neck": {"neck"}, "ear": {"rear;lear", "lear;rear"}, "ring": {"rfinger;lfinger", "lfinger;rfinger"}}
WEAPONS = {
    **{key: kit["weapon"] for key, kit in KITS.items()},
    "rapier": ("RAPIER", "rhand", False),
    "pistols": ("PISTOLS", "lrhand", False),
    "sword": ("SWORD", "rhand", False),
    "orc_mage": ("BLUNT", "rhand", True),
}
# Запечатанные экземпляры из наборов 542. Выпуск остаётся в инвентаре напарника.
WEAPONS_76 = {
    "dual": 97963, "pole": 97302, "tank": 93291, "bow": 93292,
    "dagger": 93294, "mage": 96269, "healer": 98944, "bigsword": 93293,
    "fist": 97961, "blunt": 93295, "ancient": 97957, "rapier": 97959,
    "sword": 93291, "pistols": 95422,
}
ORC_MAGES = {115, 116}
ARMOR_76 = {"HEAVY": (93141, 93142), "LIGHT": (93317, 93318), "MAGIC": (93735, 93736)}
# Орфен восстанавливает MP от урона, Антарас — HP. Эпическая пара выдаётся с 76-го уровня.
EARRINGS_76 = (95328, 95332)
EPIC_EARRING_NAMES = {"Orfen's Earring", "Aztacan's Earring", "Zaken's Earring", "Antharas' Earring"}
JEWELRY_76 = {
    "physical": (95327, 95330, 95333),
    "magical": (95329, 97074, 95333),
    "tank": (95329, 95330, 95333),
}
ACCESSORIES_76 = (
    (93300, 0), (93301, 10), (94166, 9), (100545, 9), (91862, 9),
    (96962, 0), (96964, 0), (96967, 0),
    (91745, 8), (92018, 8), (92403, 8), (94119, 8), (91061, 8), (91084, 0),
    (93128, 8), (93129, 8), (93130, 8), (93131, 8), (93132, 8),
    (102814, 0), (102834, 0), (99978, 0), (92042, 0), (92102, 0),
)
REQUESTED_SPECIAL_WEAPONS = set(WEAPONS_76.values()) | {92409, 96758}
SPECIAL_WEAPON_NAMES = ("frost lord", "giran", "zaken's blood", "core's plasmic", "orfen's venom", "beleth's soul eater", "queen ant's stone", "aztacan's oracle", "juriel's dual", "anais' fists", "baium's thunder", "anakim's divine", "gorde's flame", "galaxia's ancient", "phiriel's rapier")


def available(game, item_id, who):
    item = game.items[item_id]
    return (
        not game.npc_only(item)
        and item.get("time", "0") in ("0", "-1")
        and not any(word.lower() in item["name"].lower() for word in SKIP_WEAPON_WORDS)
        and game.wearable(item_id, who)
    )


def choose(game, indexes, key, grade_index, who):
    """Если грейда нет, оставить совместимую вещь предыдущей ступени."""
    for grade, _ in reversed(GRADES[:grade_index + 1]):
        choices = [item_id for item_id in indexes.get((key, grade), ())
                   if available(game, item_id, who) and (grade != "NONE" or item_id < 9000 or key == "sigil")]
        if choices:
            if key in JEWELRY_SLOTS:
                stat = "mDef"
            elif key in {"lhand", "sigil"}:
                stat = "pDef"
            else:
                stat = "mAtk" if WEAPONS[key][2] else "pAtk"
            return max(choices, key=lambda item_id: (game.stat(item_id, stat), -item_id))
    return None


def indexes(game):
    result = {}
    for item_id, item in sorted(game.items.items()):
        body = item.get("bodypart")
        grade = item.get("crystal_type", "NONE")
        for key, bodies in JEWELRY_SLOTS.items():
            if body in bodies and item["name"] not in EPIC_EARRING_NAMES:
                result.setdefault((key, grade), []).append(item_id)
        if body == "lhand" and item.get("commissionItemType") == "SHIELD":
            result.setdefault(("lhand", grade), []).append(item_id)
        if body == "lhand" and item.get("armor_type") == "SIGIL":
            result.setdefault(("sigil", grade), []).append(item_id)
        if item["type"] != "Weapon":
            continue
        if item_id in REQUESTED_SPECIAL_WEAPONS or any(word in item["name"].lower() for word in SPECIAL_WEAPON_NAMES):
            continue
        signature = (item.get("weapon_type"), body, item.get("is_magic_weapon") == "true")
        for key, weapon in WEAPONS.items():
            if signature == weapon or (key in ("mage", "healer") and signature in {
                ("BLUNT", "rhand", True), ("BLUNT", "lrhand", True)
            }):
                result.setdefault((key, grade), []).append(item_id)
    return result


def best_armor_slot(game, grade, slot, who, armor=None):
    bodies = {slot, "fullarmor"} if slot == "chest" else {slot}
    candidates = [item_id for item_id, item in game.items.items() if item.get("crystal_type", "NONE") == grade
                  and (grade != "NONE" or item_id < 9000) and item.get("bodypart") in bodies
                  and (armor is None or item.get("armor_type") == armor)
                  and game.stat(item_id, "pDef") > 0 and available(game, item_id, who)]
    return max(candidates, key=lambda item_id: (game.stat(item_id, "pDef"), -item_id), default=None)


def gear(game, item_indexes, chain, name, kit, race, female):
    magic = WEAPONS[kit][2]
    armor = armor_type(kit)
    weapon_kit = "orc_mage" if chain[-1] in ORC_MAGES else kit
    for index, (grade, level) in enumerate(GRADES):
        who = {"level": level, "cls": chain[tier_index(level)], "race": race, "sex": "F" if female else "M"}
        if level == 1:
            parts = game.initial_gear(chain[0])
            for slot in ARMOR_SLOTS:
                item_id = best_armor_slot(game, grade, slot, who, armor if slot in {"chest", "legs"} else None)
                if item_id is not None:
                    parts[slot] = item_id
            initial_kit = weapon_kit if kit not in {"ancient", "dual", "rapier", "pistols", "bigsword"} else "sword"
            weapon = choose(game, item_indexes, initial_kit, index, who)
            if weapon is not None:
                parts["rhand"] = weapon
        else:
            sets = game.armor_sets().get(grade, ())
            suitable = [
                slots for slots in sets if game.items[slots["chest"]].get("armor_type") == armor
                and all(available(game, slots[s], who) for s in ARMOR_SLOTS if s in slots)
            ]
            selected = max(suitable, key=lambda slots: sum(game.stat(slots[s], "pDef") for s in ARMOR_SLOTS if s in slots), default={})
            parts = {s: selected[s] for s in ARMOR_SLOTS if s in selected}
            for slot in ("head", "gloves", "feet"):
                if slot not in parts:
                    item_id = best_armor_slot(game, grade, slot, who)
                    if item_id is not None:
                        parts[slot] = item_id
            weapon = choose(game, item_indexes, weapon_kit, index, who)
            if weapon is None:
                raise ValueError(f"{name}, {grade}: нет подходящего оружия {kit}")
            parts["rhand"] = weapon
        for slot in JEWELRY_SLOTS:
            item_id = choose(game, item_indexes, slot, index, who)
            if item_id is not None:
                parts[slot] = item_id
        if not parts.get("rhand") or not all(game.wearable(i, who) for i in parts.values()):
            raise ValueError(f"{name}, {grade}: недопустимый комплект {parts}")
        if game.items[parts["rhand"]].get("bodypart") == "lrhand" or (armor == "MAGIC" and chain[-1] not in ORC_MAGES):
            parts.pop("lhand", None)
            sigil = choose(game, item_indexes, "sigil", index, who)
            if sigil is not None:
                parts["lhand"] = sigil
        elif shield := choose(game, item_indexes, "lhand", index, who):
            parts["lhand"] = shield
        if "chest" in parts and game.items[parts["chest"]].get("bodypart") in ("fullarmor", "onepiece"):
            parts.pop("legs", None)
        parts["shots"] = game.blessed_spiritshot(grade) if magic else game.soulshot(grade)
        yield {"minLevel": str(level), "grade": grade, "enchant": "4", **{key: str(value) for key, value in parts.items()}}


def armor_type(kit):
    return "HEAVY" if kit == "sword" else KITS.get(kit, KITS["dagger"])["armor"]


def elite_gear(game, class_id, kit, race, female):
    armor = armor_type(kit)
    chest, legs = ARMOR_76[armor]
    weapon = 96758 if class_id in ORC_MAGES else 97963 if class_id == 100 else WEAPONS_76[kit]
    parts = {"minLevel": 76, "grade": "A", "enchant": 5, "weaponEnchant": 6,
             "chest": chest, "legs": legs, "head": 94084, "gloves": 93076 if armor == "MAGIC" else 94264,
             "feet": 94086, "rhand": weapon}
    weapon_data = game.items[weapon]
    shield = (kit in {"tank", "sword", "blunt"} and class_id != 100) or class_id in ORC_MAGES
    parts["lhand"] = 94302 if shield and weapon_data["bodypart"] == "rhand" else 94300
    style = "tank" if kit == "tank" and class_id != 100 else "magical" if armor == "MAGIC" else "physical"
    extras = [(item_id, 4) for item_id in (*EARRINGS_76, *JEWELRY_76[style])] + list(ACCESSORIES_76)
    extras.append((102824 if armor == "MAGIC" else 102804, 0))
    who = {"level": 76, "cls": class_id, "race": race, "sex": "F" if female else "M"}
    for item_id in [parts[slot] for slot in (*ARMOR_SLOTS, "rhand", "lhand") if slot in parts] + [item_id for item_id, _ in extras]:
        item = game.items[item_id]
        if game.npc_only(item) or item.get("time", "0") not in ("0", "-1") or not game.wearable(item_id, who):
            raise ValueError(f"Класс {class_id}: предмет {item_id} недоступен на 76-м уровне")
    parts["shots"] = game.blessed_spiritshot("A") if weapon_data.get("is_magic_weapon") == "true" else game.soulshot("A")
    return {key: str(value) for key, value in parts.items()}, extras


def generate(data):
    game = Data(data)
    trees, _ = read_trees(data)
    leaves = trees.keys() - {tree["parent"] for tree in trees.values()}
    if leaves != PROFESSIONS.keys():
        raise ValueError(f"ветки 542: без профиля {sorted(leaves - PROFESSIONS.keys())}, лишние {sorted(PROFESSIONS.keys() - leaves)}")
    item_indexes = indexes(game)
    root = ET.Element("list", {
        "xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance",
        "xsi:noNamespaceSchemaLocation": "xsd/L2HubPhantoms.xsd",
    })
    root.append(ET.Comment(" L2Hub: шаблоны по профессии. Генератор — python -m companions.professions_542. "))
    for class_id, (label, kit, *roles) in PROFESSIONS.items():
        chain = ancestors(trees, class_id)
        race = RACES[chain[0]]
        female = chain[0] in FEMALE_STARTS
        name = f"Profession{class_id}"
        role = roles[0] if roles else "DAMAGE"
        group = SPECIAL_GROUPS.get(class_id, role if roles else KIT_GROUPS.get(kit, "WARRIOR"))
        phantom = ET.SubElement(root, "phantom", {
            "profile": f"profession-{class_id}", "name": name, "role": role,
            "classes": ",".join(map(str, chain)), "female": str(female).lower(),
            "face": "0", "hairStyle": "0", "hairColor": "0", "x": "83399", "y": "148148", "z": "-3400",
            "professionGroup": group, "professionRace": race, "professionRu": label,
            "professionEn": game.classes[class_id][0],
        })
        for attrs in gear(game, item_indexes, chain, name, kit, race, female):
            ET.SubElement(phantom, "gear", attrs)
        attrs, extras = elite_gear(game, class_id, kit, race, female)
        advanced = ET.SubElement(phantom, "gear", attrs)
        for item_id, enchant in extras:
            ET.SubElement(advanced, "item", {"id": str(item_id), "enchant": str(enchant)})
    ET.indent(root, space="\t")
    return ET.tostring(root, encoding="utf-8", xml_declaration=True) + b"\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path, help="dist/game/data собранной Essence 542")
    parser.add_argument("output", type=Path, help="выходной L2HubProfessionCompanions.xml")
    args = parser.parse_args()
    xml = generate(args.data)
    args.output.write_bytes(xml)
    print(f"Выгружено {len(PROFESSIONS)} профессий: {args.output}")


if __name__ == "__main__":
    main()
