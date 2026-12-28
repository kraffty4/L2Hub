# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Подписи NPC, предметов и особых зон Essence 542 по ID клиента."""

from hashlib import sha256
from struct import Struct

from .essence_skill_names import _CYRILLIC, _FOOTER, _read_compact, _string_count
from .essence_zone_texts import ZONE_TEXTS


_UINT = Struct("<I")
_ITEM = Struct("<II")
_ZONE_TITLES = {
    4: ("Forgotten Garden", "Забытый Сад"),
    11: ("Alligator Island", "Остров Аллигаторов"),
    26: ("Tower of Insolence", "Башня Дерзости"),
    27: ("Kelbim's Fortress", "Крепость Кельбима"),
    28: ("Pagan Temple", "Языческий Храм"),
    29: ("Celestial Tower", "Небесная Башня"),
    30: ("Aztacan's Temple", "Храм Азтакана"),
    32: ("Ancient Ruins", "Древние Руины"),
    34: ("Water Dragon's Canyon", "Каньон Дракона Воды"),
    35: ("Ironheart Fortress", "Крепость Железного Сердца"),
    37: ("Whispering Woods", "Лес Ветров"),
    38: ("Mother Tree's Orphanage", "Приют Древа Жизни"),
    108: ("Training Zone", "Тренировочное Подземелье"),
    110: ("Transcendent Instance Zone", "Невероятная временная зона"),
    111: ("Iron Supply Depot", "Железная База Снабжения"),
    114: ("Dwelling of Spirits", "Обитель Духов"),
    115: ("Wolfmen Checkpoint", "Застава Волколаков"),
    118: ("Giran Harbor", "Гавань Гирана"),
    119: ("Mafia's Secret Hideout", "Тайное Убежище Мафии"),
    120: ("Antharas' Nest", "Гнездо Антараса"),
    121: ("Contest Forest", "Лес Состязаний"),
    122: ("Camille's Gate", "Врата Камиль"),
    9999999: ("Alligator Island", "Остров Аллигаторов"),
}
_MAP_ZONE_TITLES = {
    1639087: _ZONE_TITLES[35],
    1639089: ("Ironheart Fortress' Supply Depot", "База Снабжения Крепости Железного Сердца"),
    1180295: _ZONE_TITLES[26],
    1180298: _ZONE_TITLES[26],
    1507412: ("Tower of Insolence (1st Floor)", "Башня Дерзости (1-й этаж)"),
    1507413: ("Tower of Insolence (2nd Floor)", "Башня Дерзости (2-й этаж)"),
    1507414: ("Tower of Insolence (3rd Floor)", "Башня Дерзости (3-й этаж)"),
    1507415: ("Tower of Insolence (4th Floor)", "Башня Дерзости (4-й этаж)"),
    1507416: ("Tower of Insolence (5th Floor)", "Башня Дерзости (5-й этаж)"),
    1507417: ("Tower of Insolence (6th Floor)", "Башня Дерзости (6-й этаж)"),
    1507418: ("Tower of Insolence (7th Floor)", "Башня Дерзости (7-й этаж)"),
    1507419: ("Tower of Insolence (8th Floor)", "Башня Дерзости (8-й этаж)"),
    1507420: ("Tower of Insolence (9th Floor)", "Башня Дерзости (9-й этаж)"),
    1507407: ("Tower of Insolence (10th Floor)", "Башня Дерзости (10-й этаж)"),
    1507408: ("Tower of Insolence (11th Floor)", "Башня Дерзости (11-й этаж)"),
    1507409: ("Tower of Insolence (12th Floor)", "Башня Дерзости (12-й этаж)"),
    1507410: ("Tower of Insolence (13th Floor)", "Башня Дерзости (13-й этаж)"),
    1507411: ("Tower of Insolence (14th Floor)", "Башня Дерзости (14-й этаж)"),
    0: ("Neutral Waterways", "Нейтральные Воды"),
    1: ("Talking Island", "Говорящий Остров"),
    2: ("Gludio Territory", "Земли Глудио"),
    3: ("Dion Territory", "Земли Диона"),
    4: ("Giran Territory", "Земли Гирана"),
    5: ("Dark Forest", "Темный Лес"),
    6: ("Elven Forest", "Эльфийский Лес"),
    7: ("Oren Territory", "Земли Орена"),
    8: ("Aden Territory", "Земли Адена"),
    9: ("Innadril Territory", "Земли Иннадрила"),
    10: ("Misty Mountains", "Туманные Горы"),
    11: ("Gludio Territory", "Земли Глудио"),
    1442239: ("Dragon Valley (west)", "Долина Драконов (запад)"),
    13: ("Liona", "Лион"),
    14: ("Schuttgart Territory", "Земли Шутгарта"),
    15: ("Wasteland", "Пустошь"),
    1179664: ("Fellmere Lake", "Озеро Фельмер"),
    1245201: ("Ant Nest", "Муравейник"),
    1114130: ("Gludin Arena", "Арена Глудина"),
    1245203: ("Gludio Castle", "Замок Глудио"),
    1245204: ("Gludio", "Глудио"),
    1114133: ("Gludin", "Деревня Глудин"),
    1114134: ("Gludin Harbor", "Гавань Глудина"),
    1179671: ("Gludio Territory", "Земли Глудио"),
    1179672: ("Gludio Territory", "Земли Глудио"),
    1114138: ("Gludio Territory", "Земли Глудио"),
    1179675: ("Ruins of Agony", "Руины Страданий"),
    1179676: ("Gludio Territory", "Земли Глудио"),
    1245213: ("Gludio Territory", "Земли Глудио"),
    1114142: ("Orc Barracks", "Лагерь Орков"),
    1179679: ("Abandoned Camp", "Заброшенный Лагерь"),
    1376288: ("Gludio Territory", "Земли Глудио"),
    1376289: ("Elven Ruins", "Эльфийские Руины"),
    1376290: ("Neutral Waterways", "Нейтральные Воды"),
    1441833: ("Giran Arena", "Арена Гирана"),
    1507370: ("Giran Castle", "Замок Гиран"),
    1441835: ("Giran", "Гиран"),
    1376300: ("Giran Harbor", "Гавань Гирана"),
    1572909: ("Antharas' Lair", "Логово Антараса"),
    1441838: ("Death Pass", "Долина Смерти"),
    1310767: ("Dion Castle", "Замок Дион"),
    1310768: ("Dion", "Дион"),
    1310769: ("Monster Race Track", "Ипподром Монстров"),
    1376306: ("Dion Territory", "Земли Диона"),
    1376307: ("Death Knight Fortress", "Крепость Рыцарей Смерти"),
    1310778: ("Floran Village", "Деревня Флоран"),
    1310779: ("Bee Hive", "Пасека"),
    1310777: ("Schuttgart Territory", "Земли Шутгарта"),
    1310781: ("Frozen Waterfalls", "Замерзший Водопад"),
    1179710: ("Orc Village", "Деревня Орков"),
    1179711: ("Pa'agrio Temple", "Храм Паагрио"),
    1507392: ("Dwarven Village", "Деревня Гномов"),
    1638465: ("Schuttgart Territory", "Земли Шутгарта"),
    1572930: ("Schuttgart Territory", "Земли Шутгарта"),
    1507395: ("Strip Mine", "Рудник Возрождения"),
    1638470: ("Silent Valley", "Долина Безмолвия"),
    1638473: ("Aden Territory", "Земли Адена"),
    1507402: ("Hunters' Village", "Деревня Охотников"),
    1572957: ("Coliseum", "Колизей"),
    1507425: ("Orc Fortress", "Крепость Орков"),
    1441890: ("Bandit Stronghold", "Лагерь Разбойников"),
    1441891: ("Ivory Tower", "Башня Слоновой Кости"),
    1441892: ("Oren Castle", "Замок Орен"),
    1441893: ("Oren", "Орен"),
    1441894: ("Plains of the Lizardmen", "Долина Ящеров"),
    1376360: ("Sea of Spores", "Море Спор"),
    1245290: ("Swampland", "Топи"),
    1310827: ("Dark Elf Village", "Деревня Темных Эльфов"),
    1310828: ("Shillien's Temple", "Храм Шилен"),
    1179757: ("Altar of Rites", "Церемониальный Алтарь"),
    1179758: ("Kelbim's Fortress", "Крепость Кельбима"),
    1376367: ("Shadow of the Mother Tree", "Тень Древа Жизни"),
    1376368: ("Iris Lake", "Радужное Озеро"),
    1376369: ("Elven Village", "Эльфийская Деревня"),
    1310834: ("Oren Territory", "Земли Орена"),
    1376371: ("Starlight Waterfall", "Водопад Звездного Сияния"),
    1507450: ("Tour Boat Dock", "Пристань Паромов"),
    1048717: ("GM Consultation Service", "Комната GM"),
    1114255: ("Oracle of Dusk", "Оракул Заката"),
    1114256: ("Gludio Territory", "Земли Глудио"),
    1114257: ("Oracle of Dusk", "Оракул Заката"),
    1114258: ("Dark Forest", "Темный Лес"),
    1179795: ("Fellmere Lake", "Озеро Фельмер"),
    1114260: ("Fellmere Lake", "Озеро Фельмер"),
    1245333: ("Gludio Territory", "Земли Глудио"),
    1179798: ("Gludio Territory", "Земли Глудио"),
    1245335: ("Gludio Territory", "Земли Глудио"),
    1179800: ("Forgotten Temple", "Забытый Храм"),
    1179805: ("Gludio Territory", "Земли Глудио"),
    1441950: ("Oren Territory", "Земли Орена"),
    1114272: ("Gludio Territory", "Земли Глудио"),
    1179809: ("Entrance to Necropolis of Devotion", "Вход в Молитвенный Некрополь"),
    1179811: ("Altar of Rites", "Церемониальный Алтарь"),
    1245350: ("Catacombs", "Катакомбы"),
    1245352: ("Dark Forest", "Темный Лес"),
    1376425: ("Dion Territory", "Земли Диона"),
    1376426: ("Dion Territory", "Земли Диона"),
    1376427: ("Giran Territory", "Земли Гирана"),
    1507501: ("Catacombs", "Катакомбы"),
    1507502: ("Gorgon Flower Garden", "Сад Горгон"),
    1507503: ("Alligator Island", "Остров Аллигаторов"),
    1573040: ("Catacombs", "Катакомбы"),
    1638578: ("Antharas' Nest", "Гнездо Антараса"),
    1245363: ("Wasteland", "Пустошь"),
    1310900: ("Liona", "Лион"),
    1310901: ("Elven Forest", "Эльфийский Лес"),
    1179830: ("Gludio Territory", "Земли Глудио"),
    1573047: ("Schuttgart Territory", "Земли Шутгарта"),
    1638584: ("Schuttgart Territory", "Земли Шутгарта"),
    1638585: ("Giant's Cave", "Пещера Гигантов"),
    1638610: ("Giant's Cave", "Пещера Гигантов"),
    1638611: ("Aden Territory", "Земли Адена"),
    1245370: ("Undine Waterfall", "Водопад Ундины"),
    1441979: ("Gods' Falls", "Водопад Богов"),
    1638588: ("Fields of Massacre", "Поле Брани"),
    1245373: ("Immortal Plateau (north)", "Плато Бессмертия (север)"),
    1245374: ("Immortal Plateau (north)", "Плато Бессмертия (север)"),
    1245375: ("Immortal Plateau (north)", "Плато Бессмертия (север)"),
    1310912: ("Immortal Plateau (north)", "Плато Бессмертия (север)"),
    1310913: ("Immortal Plateau (north)", "Плато Бессмертия (север)"),
    1245378: ("Immortal Plateau, Southern Region", "Плато Бессмертия (юг)"),
    1310915: ("Immortal Plateau, Southern Region", "Плато Бессмертия (юг)"),
    1310916: ("Immortal Plateau, Southern Region", "Плато Бессмертия (юг)"),
    1179845: ("Valley of Heroes", "Долина Героев"),
    1245382: ("Valley of Heroes", "Долина Героев"),
    1507527: ("Frozen Valley", "Замерзшая Долина"),
    1507528: ("Western Mining Zone", "Западные Рудники"),
    1507529: ("Western Mining Zone", "Западные Рудники"),
    1573066: ("Western Mining Zone", "Западные Рудники"),
    1573067: ("Western Mining Zone", "Западные Рудники"),
    1573068: ("Eastern Mining Zone", "Восточные Рудники"),
    1573069: ("Eastern Mining Zone", "Восточные Рудники"),
    1638606: ("Eastern Mining Zone", "Восточные Рудники"),
    1638607: ("Eastern Mining Zone", "Восточные Рудники"),
    1573073: ("Plains of Glory", "Равнины Славы"),
    1573076: ("War-Torn Plains", "Равнины Неистовства"),
    1638613: ("War-Torn Plains", "Равнины Неистовства"),
    1507542: ("Gorgon Flower Garden", "Сад Горгон"),
    1507543: ("Gorgon Flower Garden", "Сад Горгон"),
    1442008: ("Giran Territory", "Земли Гирана"),
    1442009: ("Giran Territory", "Земли Гирана"),
    1245408: ("Shillien's Garden", "Сад Шилен"),
    1310945: ("Shillien's Garden", "Сад Шилен"),
    1376482: ("Shillien's Garden", "Сад Шилен"),
    1179875: ("Forest of Sacrifice", "Жертвенный Лес"),
    1245412: ("Forest of Sacrifice", "Жертвенный Лес"),
    1442023: ("Oren Territory", "Земли Орена"),
    1442024: ("Oren Territory", "Земли Орена"),
    1507565: ("Hunters' Valley", "Долина Охотников"),
    1442030: ("Aden Territory", "Земли Адена"),
    1442031: ("Ivory Tower", "Башня Слоновой Кости"),
    1442032: ("Ivory Tower", "Башня Слоновой Кости"),
    1310962: ("Floran Agricultural Area", "Угодья Флорана"),
    1310963: ("Floran Agricultural Area", "Угодья Флорана"),
    1310964: ("Dion Territory", "Земли Диона"),
    1376501: ("Dion Territory", "Земли Диона"),
    1114361: ("Gludio Territory", "Земли Глудио"),
    1114362: ("Gludio Territory", "Земли Глудио"),
    1179899: ("Gludio Territory", "Земли Глудио"),
    1179900: ("Entrance to Ruins", "Вход в Руины"),
    1179901: ("Entrance to Ruins", "Вход в Руины"),
    1245438: ("Entrance to Ruins", "Вход в Руины"),
    1114367: ("Gludio Territory", "Земли Глудио"),
    1114368: ("Fairy-invaded Lands", "Захваченные Феями Земли"),
    1179905: ("Gludio Territory", "Земли Глудио"),
    1179906: ("Gludio Territory", "Земли Глудио"),
    1048835: ("Talking Island (west)", "Говорящий Остров (запад)"),
    1048836: ("Talking Island (west)", "Говорящий Остров (запад)"),
    1048837: ("Talking Island (west)", "Говорящий Остров (запад)"),
    1114374: ("Talking Island, Eastern Territory", "Говорящий Остров (восток)"),
    1114375: ("Talking Island, Eastern Territory", "Говорящий Остров (восток)"),
    1114376: ("Talking Island, Eastern Territory", "Говорящий Остров (восток)"),
    1179914: ("Talking Island, Eastern Territory", "Говорящий Остров (восток)"),
    1310987: ("Monster Arena", "Арена Монстров"),
    268: ("Goddard Territory", "Земли Годдарда"),
    1573133: ("Goddard", "Годдард"),
    1573134: ("Goddard Castle", "Замок Годдард"),
    1573135: ("Goddard Territory", "Земли Годдарда"),
    1573136: ("Hot Springs", "Горячие Источники"),
    1638673: ("Forge of Gods' Upper Level", "Верхний Уровень Кузницы Богов"),
    1638674: ("Forge of Gods' Lower Level", "Нижний Уровень Кузницы Богов"),
    1638675: ("Forge of Gods' Upper Level", "Верхний Уровень Кузницы Богов"),
    1638676: ("Forge of Gods' Lower Level", "Нижний Уровень Кузницы Богов"),
    1573141: ("Morgos' Military Base", "Военная База Моргоса"),
    1638678: ("Goddard Territory", "Земли Годдарда"),
    1638679: ("Goddard Territory", "Земли Годдарда"),
    1638680: ("Four Sepulchers", "Четыре Гробницы"),
    1638681: ("Four Sepulchers", "Четыре Гробницы"),
    1638682: ("Four Sepulchers", "Четыре Гробницы"),
    1638687: ("Gorde Canyon", "Каньон Горда"),
    1638688: ("Forge of Gods", "Кузница Богов"),
    1507617: ("Xilenos Fortress", "Крепость Фавносов"),
    1638705: ("Forest of Mirrors", "Лес Зеркал"),
    1245491: ("Wasteland", "Пустошь"),
    1376564: ("Death Pass", "Долина Смерти"),
    1507637: ("Death Pass", "Долина Смерти"),
    311: ("Olympic Stadium", "Олимпийский Стадион"),
    1507642: ("Hardin's Academy", "Академия Хардина"),
    1245535: ("Immortal Plateau", "Плато Бессмертия"),
    352: ("Spine Mountains", "Горный Хребет"),
    1573217: ("Eastern Border Outpost", "Восточная Пограничная Застава"),
    1114474: ("Underground Labyrinth", "Подземный Лабиринт"),
    1376715: ("Underground Camp", "Подземный Лагерь"),
    1245651: ("Ant Nest", "Муравейник"),
    6488556: ("Border", "Пограничье"),
    1310772: ("Dion Territory", "Земли Диона"),
    1310773: ("Dion Territory", "Земли Диона"),
    1310774: ("Cruma Tower", "Башня Крумы"),
    1311265: ("Cruma Tower: 1st Floor", "Башня Крумы: 1-й этаж"),
    1310775: ("Cruma Tower: 2nd Floor", "Башня Крумы: 2-й этаж"),
    1310776: ("Cruma Tower: 3rd Floor", "Башня Крумы: 3-й этаж"),
    1311266: ("Cruma Tower: 1st Floor", "Башня Крумы: 1-й этаж"),
    1311269: ("Cruma Tower: 2nd Floor", "Башня Крумы: 2-й этаж"),
    1311270: ("Cruma Tower: 3rd Floor", "Башня Крумы: 3-й этаж"),
    1114147: ("Talking Island Village", "Деревня Говорящего Острова"),
    1114148: ("Sedrick's Training Hall", "Школа Седрика"),
    1114149: ("Einhovant's School of Magic", "Школа Магии Айнховант"),
    1048614: ("Obelisk of Victory", "Обелиск Победы"),
    1048615: ("Singing Waterfall", "Поющий Водопад"),
    1572940: ("Aden Castle", "Замок Аден"),
    1572941: ("Aden", "Аден"),
    1572932: ("Forest of Mirrors", "Лес Зеркал"),
    1638471: ("Cemetery", "Кладбище"),
    1572936: ("Narsell Lake", "Озеро Нарсилл"),
    1638475: ("Seal of Shillien", "Запретные Врата"),
    1638494: ("Devastated Castle", "Разоренный Замок"),
    1048879: ("Dungeon of Abyss", "Тюрьма Бездны"),
    1376375: ("Devil's Isle", "Остров Дьявола"),
    1311075: ("Primeval Plains", "Первобытная Равнина"),
    1311076: ("Lost Nest", "Затерянное Гнездо"),
    1311077: ("Primeval Isle", "Первобытный Остров"),
    1245543: ("Gludio Territory", "Земли Глудио"),
    1311081: ("Primeval Isle Wharf", "Пристань Первобытного Острова"),
    1245584: ("Catacombs", "Катакомбы"),
    1573265: ("Catacombs", "Катакомбы"),
    1245586: ("Catacombs", "Катакомбы"),
    1180051: ("Entrance to Necropolis of Devotion", "Вход в Молитвенный Некрополь"),
    1573268: ("Forest of Mirrors", "Лес Зеркал"),
    1638805: ("Land of Winds", "Земля Ветров"),
    1442198: ("Garden of Eva", "Сады Богини Евы"),
    1704343: ("Residence of King Procella", "Логово Короля Прочеллы"),
    1704344: ("Residence of King Ignis", "Логово Короля Игниса"),
    1704345: ("Residence of Queen Nebula", "Логово Королевы Небулы"),
    1704346: ("Residence of King Petram", "Логово Короля Петрама"),
    1245595: ("Catacomb of Dark Omens", "Катакомбы Темного Пророчества"),
    1638812: ("Disciple's Necropolis", "Некрополь Апостолов"),
    1638813: ("Disciple's Necropolis", "Некрополь Апостолов"),
    1245600: ("Anakim's Sanctum", "Обитель Анаким"),
    1638817: ("Lilith's Sanctum", "Обитель Лилит"),
    1638818: ("Fields of Massacre", "Поле Брани"),
    1114531: ("Last Imperial Tomb", "Гробница Последнего Императора"),
    1311140: ("Ancient Pirates' Tomb", "Гробница Древних Пиратов"),
    1638821: ("Olympic Stadium", "Олимпийский Стадион"),
    422: ("Isle of Souls", "Остров Душ"),
    1049000: ("Kamael Village", "Деревня Камаэль"),
    1049001: ("Cave of Souls", "Пещера Душ"),
    1049002: ("Hill of Hope", "Холм Надежды"),
    1049003: ("Golden Hills", "Золотые Холмы"),
    1180076: ("Necropolis of Devotion", "Молитвенный Некрополь"),
    1638829: ("Fields of Massacre", "Поле Брани"),
    1638830: ("Fields of Massacre", "Поле Брани"),
    1114543: ("Forest of the Ancient", "Лес Древних"),
    1049008: ("Orc Barracks", "Лагерь Орков"),
    1376689: ("Death Knight Base", "База Рыцарей Смерти"),
    1376690: ("1st Training Grounds", "Первая тренировочная площадка"),
    1376691: ("2nd Training Grounds", "Вторая тренировочная площадка"),
    1114548: ("Fantasy Isle", "Остров Грез"),
    1114549: ("Underground Labyrinth", "Подземный Лабиринт"),
    1180086: ("Fantasy Isle", "Остров Грез"),
    1180087: ("Kratei's Cube", "Куб Кратеи"),
    1573304: ("Morgos' Military Base", "Военная База Моргоса"),
    1180089: ("Sel Mahum Base", "Лагерь Ракшасов"),
    1049018: ("Primeval Garden", "Первобытный Сад"),
    1049019: ("Dwelling of Spirits", "Обитель Духов"),
    1311164: ("Spirit Resting Place", "Место Отдыха Духов"),
    1376701: ("Wild Beast Reserve", "Загон Диких Зверей"),
    1507776: ("Dragon Valley (east)", "Долина Драконов (восток)"),
    1245630: ("Ant Nest", "Муравейник"),
    1311169: ("Hellbound", "Остров Ада"),
    1311170: ("Ivory Tower Camp", "Лагерь Башни Слоновой Кости"),
    1311171: ("Beleth's Magic Circle", "Волшебные Мегалиты Белефа"),
    1311172: ("Satina's Laboratory", "Лаборатория Сатины"),
    1245637: ("Beleth's Magic Circle", "Волшебные Мегалиты Белефа"),
    1507782: ("Wind Village", "Обитель Ветров"),
    1507783: ("Quiet Plain", "Равнина Тишины"),
    1507784: ("Whispering Woods", "Лес Ветров"),
    1311177: ("Otherworldly Tower", "Потусторонняя Башня"),
    1507944: ("Frost Lord's Castle", "Замок Монарха Льда"),
    1573481: ("Frost Lord's Castle", "Замок Монарха Льда"),
    1507946: ("Frozen Canyon", "Замерзший Каньон"),
    1507949: ("Freya's Garden", "Сад Фреи"),
    1573486: ("Oel Mahum Forest", "Лес Сфинксов"),
    1573487: ("Morgos' Military Base", "Военная База Моргоса"),
    1704560: ("Garden of Genesis", "Сад Бытия"),
    1114737: ("Elmoreden Tower: 1st Floor", "Башня Эльморадена: 1-й этаж"),
    1114738: ("Elmoreden Tower: 2nd Floor", "Башня Эльморадена: 2-й этаж"),
    1114739: ("Elmoreden Tower: 3rd Floor", "Башня Эльморадена: 3-й этаж"),
    1245812: ("Steel Citadel: 1st Floor", "Стальная Цитадель: 1-й этаж"),
    1245813: ("Steel Citadel: 2nd Floor", "Стальная Цитадель: 2-й этаж"),
    1245814: ("Steel Citadel: 3rd Floor", "Стальная Цитадель: 3-й этаж"),
    1245815: ("Steel Citadel: 4th Floor", "Стальная Цитадель: 4-й этаж"),
    1245816: ("Steel Citadel: 5th Floor", "Стальная Цитадель: 5-й этаж"),
    1245817: ("Steel Citadel: 6th Floor", "Стальная Цитадель: 6-й этаж"),
    1245818: ("Steel Citadel: 7th Floor", "Стальная Цитадель: 7-й этаж"),
    1245819: ("Steel Citadel: 8th Floor", "Стальная Цитадель: 8-й этаж"),
    1245820: ("Steel Citadel: 9th Floor", "Стальная Цитадель: 9-й этаж"),
    1245821: ("Steel Citadel: 10th Floor", "Стальная Цитадель: 10-й этаж"),
    1311358: ("Steel Citadel: 11th Floor", "Стальная Цитадель: 11-й этаж"),
    1311359: ("Beleth's Dimension", "Пространство Белефа"),
    1376896: ("Gustav's Fortress", "Крепость Густава"),
    1507969: ("Benedict's Monastery", "Монастырь Бенедикта"),
    1704578: ("Ventus' Temple", "Храм Вентуса"),
    787075: ("Red Draconid Fortress", "Крепость Красных Драконидов"),
    1507972: ("Cat Guild's Lair", "Логово Гильдии Котов"),
    1180293: ("Training Zone", "Тренировочное Подземелье"),
    1180294: ("Training Zone", "Тренировочное Подземелье"),
    1245832: ("Boss Extermination Battlefield", "Поле Битвы Истребления Боссов"),
    1245833: ("Ant Nest", "Муравейник"),
    1573515: ("Ifrit's Temple", "Храм Ифрита"),
    1114764: ("Dawn Lady's Sanctuary", "Святилище Владычицы Рассвета"),
    1049229: ("Harnak's Underground Labyrinth", "Подземный Лабиринт Харнака"),
    1442446: ("Forgotten Garden", "Забытый Сад"),
    1245839: ("Pagan Temple", "Языческий Храм"),
    1245840: ("Temple Catacomb", "Подземная Пещера Храма"),
    1180305: ("Garden of Authority", "Сад Властителя"),
    1442450: ("Assassin Hideout", "Убежище Ассасина"),
    1442451: ("Basic Training Zone", "Зона Базовой Тренировки"),
    1442452: ("Combat Training Zone", "Зона Подготовки к Бою"),
    1180310: ("Training Zone", "Тренировочное Подземелье"),
    1311383: ("Aztacan's Temple", "Храм Азтакана"),
    1114776: ("Fairy-invaded Lands", "Захваченные Феями Земли"),
    1180313: ("Leona's Dungeon", "Подземелье Леоны"),
    1180314: ("Tayga Camp", "Лагерь Тай"),
    1442459: ("Melat Lizardmen Lands", "Земли Ящеров Мелат"),
    1573532: ("Celestial Tower", "Небесная Башня"),
    1573533: ("Celestial Tower", "Небесная Башня"),
    1573534: ("Celestial Tower", "Небесная Башня"),
    1573535: ("Celestial Tower", "Небесная Башня"),
    1311392: ("Lands of Shadow", "Земли Теней"),
    1311393: ("Lands of Light", "Земли Света"),
    1311394: ("Mother Tree Village", "Деревня Древа Жизни"),
    1442467: ("Water Temple", "Храм Воды"),
    1311396: ("Mother Tree's Orphanage", "Приют Древа Жизни"),
    1311397: ("Mother Tree's Orphanage", "Приют Древа Жизни"),
    1311398: ("Mother Tree's Orphanage", "Приют Древа Жизни"),
    1704615: ("Vulcan's Furnace", "Жаровня Вулкана"),
    1704616: ("Vulcan's Lair", "Логово Вулкана"),
    1180329: ("Wasteland Oasis", "Оазис Пустоши"),
    1442474: ("Ancient Ruins", "Древние Руины"),
    1573547: ("Chromatic Highlands", "Цветное Нагорье"),
    1114796: ("Transcendent Instance Zone", "Невероятная временная зона"),
    1180333: ("Shifting Mirage", "Зыбкий Мираж"),
    1639086: ("Water Dragon's Canyon", "Каньон Дракона Воды"),
    1639088: ("Cyrax's Temple", "Храм Сайракса"),
    1180338: ("Fantasy Isle's Square", "Площадь Острова Грез"),
    1639091: ("Water Dragon's Canyon", "Каньон Дракона Воды"),
    1639092: ("Fafurion's Nest", "Гнездо Фафуриона"),
    1508021: ("Warg Settlement", "Поселение Варгов"),
    1508022: ("Forgotten Snowlands", "Забытые Снежные Земли"),
    1508023: ("Wolfmen Camp", "Лагерь Волколаков"),
    1508024: ("Wolfmen Checkpoint", "Застава Волколаков"),
    1508025: ("Frost Lake", "Замерзшее Озеро"),
    1704634: ("Orbis Temple's Upper Floor", "Верхний Этаж Храма Орбиса"),
    1704635: ("Orbis Temple's Lower Floor", "Нижний Этаж Храма Орбиса"),
    1704636: ("Orbis Temple", "Храм Орбиса"),
    1704637: ("Hall of Orbis", "Зал Орбиса"),
    1704638: ("Hall of Orbis", "Зал Орбиса"),
    1704639: ("Orbis Temple", "Храм Орбиса"),
    1704640: ("Octavis' Temple", "Храм Октависа"),
    1639105: ("Aden's Royal Cemetery", "Королевское Кладбище Адена"),
    1508034: ("Blooming Garden", "Весенний Сад"),
    1508035: ("Whispering Woods", "Лес Ветров"),
    1376964: ("Source of Evil", "Источник Зла"),
    1704645: ("Dimensional Door", "Пространственные Врата"),
    1704646: ("Dimensional Door", "Пространственные Врата"),
    1639111: ("Mafia's Secret Hideout", "Тайное Убежище Мафии"),
    1245896: ("Wasteland Spring", "Родник Пустоши"),
    1639113: ("Camille's Gate", "Врата Камиль"),
    1573578: ("Fire Dragon's Swamp", "Болото Дракона Огня"),
    1704651: ("Valakas' Nest", "Гнездо Валакаса"),
    1573580: ("Crow Island", "Остров Ворона"),
    1573581: ("Crow Village", "Деревня Ворона"),
    1573582: ("Moon Coast", "Лунное Побережье"),
    1573583: ("Horong's Bamboo Forest", "Бамбуковый Лес Хорона"),
    1704656: ("Contest Forest", "Лес Состязаний"),
}
_INSTANCE_ZONE_TITLES = {
    1032: _ZONE_TITLES[35],
    2020: ("Ironheart Fortress - Supply Depot", "Крепость Железного Сердца - База Снабжения"),
    2021: ("Ironheart Fortress - Engineer Base", "Крепость Железного Сердца - Инженерная База"),
}


class _Reader:
    def __init__(self, data: bytes):
        if not data.endswith(_FOOTER):
            raise ValueError("неподдерживаемая структура DAT")
        self.data = data
        self.end = len(data) - len(_FOOTER)
        self.offset = 0

    def read(self, size: int) -> bytes:
        start = self.offset
        self.offset += size
        if self.offset > self.end:
            raise ValueError("файл DAT обрезан")
        return self.data[start:self.offset]

    def count(self, size: int, compact: bool = False) -> int:
        count = self.compact() if compact else _UINT.unpack(self.read(4))[0]
        if not 0 <= count <= (self.end - self.offset) // size:
            raise ValueError("неверное число записей DAT")
        return count

    def compact(self) -> int:
        value, end = _read_compact(self.data, self.offset)
        self.read(end - self.offset)
        return value

    def string(self) -> tuple[str, bytes]:
        start = self.offset
        length = self.compact()
        text = self.read(-2 * length if length < 0 else length).decode("utf-16-le" if length < 0 else "cp1252")
        if length and (not text.endswith("\0") or "\0" in text[:-1]):
            raise ValueError("повреждена строка DAT")
        return text.removesuffix("\0"), self.data[start:self.offset]

    def finish(self) -> None:
        if self.offset != self.end:
            raise ValueError("неподдерживаемая структура DAT")


def _npc_rows(data: bytes) -> dict:
    reader = _Reader(data)
    rows = {}
    for _ in range(reader.count(10)):
        npc_id = _UINT.unpack(reader.read(4))[0]
        if npc_id in rows:
            raise ValueError("повторный ID в NpcName")
        rows[npc_id] = (reader.string(), reader.string(), reader.read(4))
    reader.finish()
    return rows


def npc_names(data: bytes) -> dict[int, str]:
    return {npc_id: name for npc_id, ((name, _), _, _) in _npc_rows(data).items() if _CYRILLIC.search(name)}


def _action_rows(data: bytes):
    reader = _Reader(data)
    rows = {}
    try:
        for _ in range(reader.count(26)):
            start = reader.offset
            action_id = _UINT.unpack(reader.read(4))[0]
            if action_id in rows:
                raise ValueError("повторный ID в ActionName")
            reader.read(5)
            reader.read(reader.count(4, compact=True) * 4)
            header = data[start:reader.offset]
            name = reader.string()
            resource = reader.read(8)
            description = reader.string()
            start = reader.offset
            reader.read(2)
            reader.read(reader.count(4, compact=True) * 4)
            reader.read(4)
            rows[action_id] = (header, name, resource, description, data[start:reader.offset])
    except IndexError as exc:
        raise ValueError("файл ActionName обрезан") from exc
    reader.finish()
    return rows


def translate_action_names(baseline: bytes, russian: bytes) -> bytes:
    """Русские подписи действий с исходными индексами иконок и служебными полями клиента 542."""
    base = _action_rows(baseline)
    donor = _action_rows(russian)
    result = bytearray(baseline[:4])
    for action_id, (header, name, resource, description, tail) in base.items():
        translated = donor.get(action_id)
        result.extend(header)
        result.extend(translated[1][1] if translated and _CYRILLIC.search(translated[1][0]) else name[1])
        result.extend(resource)
        result.extend(translated[3][1] if translated and _CYRILLIC.search(translated[3][0]) else description[1])
        result.extend(tail)
    return bytes(result) + _FOOTER


def translate_npc_names(baseline: bytes, russian: bytes) -> bytes:
    base = _npc_rows(baseline)
    donor = _npc_rows(russian)
    result = bytearray(baseline[:4])
    for npc_id, (name, title, color) in base.items():
        result.extend(_UINT.pack(npc_id))
        translated = donor.get(npc_id)
        for index, (text, raw) in enumerate((name, title)):
            if translated and _CYRILLIC.search(translated[index][0]) and translated[index][0] != text:
                raw = translated[index][1]
            result.extend(raw)
        result.extend(color)
    return bytes(result) + _FOOTER


def _zone_text_ranges(data: bytes, group_fields=None) -> dict[int, tuple[tuple[str, int, int], ...]]:
    reader = _Reader(data)
    rows = {}
    groups = set()

    def field() -> tuple[str, int, int]:
        start = reader.offset
        value, _ = reader.string()
        return value, start, reader.offset

    for _ in range(reader.count(5)):
        header = reader.read(5)
        groups.add(header[0])
        zone_id = _UINT.unpack_from(header, 1)[0]
        if zone_id in rows:
            raise ValueError("повторный ID в TimeZoneData")
        title = field()
        description = field()
        reader.read(reader.count(4, compact=True) * 4)
        reader.read(7)  # ресурс и параметры отображения
        schedule = field()
        reader.read(2)
        reader.read(reader.count(4, compact=True) * 4)
        rows[zone_id] = (title, description, schedule)
    group_count = reader.count(1, compact=True)
    if any(group >= group_count for group in groups):
        raise ValueError("неизвестная группа в TimeZoneData")
    for _ in range(group_count):
        value = field()
        if group_fields is not None:
            group_fields.append(value)
    reader.finish()
    return rows


def _encode_zone_text(text: str) -> bytes:
    wide = (text + "\0").encode("utf-16-le")
    length = _string_count(len(wide) // 2)
    return bytes([length[0] | 0x80]) + length[1:] + wide


def translate_zone_texts(baseline: bytes, russian: bytes | None = None) -> bytes:
    """Заменяет известные подписи, сохраняя структуру, настройки и порядок строк таблицы 542."""
    try:
        base = _zone_text_ranges(baseline)
        donor = _zone_text_ranges(russian) if russian is not None else {}
    except IndexError as exc:
        raise ValueError("файл TimeZoneData обрезан") from exc

    result = bytearray()
    copied = 0
    for zone_id, (title_field, description, schedule) in base.items():
        title, start, end = title_field
        english, translation = _ZONE_TITLES.get(zone_id, (None, None))
        if title == english:
            if zone_id in donor and _CYRILLIC.search(donor[zone_id][0][0]):
                _, ru_start, ru_end = donor[zone_id][0]
                encoded = russian[ru_start:ru_end]
            else:
                encoded = _encode_zone_text(translation)
            result.extend(baseline[copied:start])
            result.extend(encoded)
            copied = end

        for value, start, end in (description, schedule):
            translated = ZONE_TEXTS.get(sha256(value.encode("utf-8")).hexdigest()[:16])
            if translated is not None:
                result.extend(baseline[copied:start])
                result.extend(_encode_zone_text(translated))
                copied = end
    return bytes(result) + baseline[copied:]


def _location_rows(data: bytes, header_size: int, tail_size: int):
    reader = _Reader(data)
    ids = set()
    try:
        for _ in range(reader.count(header_size + 1 + tail_size)):
            header = reader.read(header_size)
            zone_id = _UINT.unpack_from(header)[0]
            if zone_id in ids:
                raise ValueError("неподдерживаемая структура DAT")
            ids.add(zone_id)
            title, raw = reader.string()
            yield header, zone_id, title, raw, reader.read(tail_size)
    except IndexError as exc:
        raise ValueError("файл DAT обрезан") from exc
    reader.finish()


def _translate_location_names(data: bytes, titles: dict[int, tuple[str, str]], header_size: int, tail_size: int) -> bytes:
    result = bytearray(data[:4])
    for header, zone_id, title, raw, tail in _location_rows(data, header_size, tail_size):
        english, russian = titles.get(zone_id, (None, None))
        result.extend(header)
        result.extend(_encode_zone_text(russian) if title == english else raw)
        result.extend(tail)
    return bytes(result) + _FOOTER


def equivalent_zone_rules(baseline: bytes, russian: bytes, table: str) -> bool:
    """Подписанный DAT можно взять целиком, если меняются только текстовые поля."""
    def rules(data: bytes) -> bytes:
        if table == "TimeZoneData_ClassicAden-eu.dat":
            groups = []
            try:
                rows = _zone_text_ranges(data, groups)
            except IndexError as exc:
                raise ValueError("файл TimeZoneData обрезан") from exc
            fields = [field for row in rows.values() for field in row] + groups
            result = bytearray()
            copied = 0
            for _, start, end in fields:
                result.extend(data[copied:start])
                copied = end
            return bytes(result) + data[copied:]
        header, tail = (14, 41) if table == "ZoneName_ClassicAden-eu.dat" else (4, 0)
        return data[:4] + b"".join(h + t for h, _, _, _, t in _location_rows(data, header, tail)) + _FOOTER

    return rules(baseline) == rules(russian)


def translate_map_zone_names(data: bytes) -> bytes:
    """Подписи карты из ZoneName. Координаты, высоты и параметры отображения остаются в записи."""
    return _translate_location_names(data, _MAP_ZONE_TITLES, header_size=14, tail_size=41)


def translate_instance_zone_names(data: bytes) -> bytes:
    """Названия инстансов из InstantZoneData по их ID."""
    return _translate_location_names(data, _INSTANCE_ZONE_TITLES, header_size=4, tail_size=0)


def read_name_pool(data: bytes) -> list[bytes]:
    reader = _Reader(data)
    pool = [reader.read(_UINT.unpack(reader.read(4))[0]) for _ in range(reader.count(4))]
    reader.finish()
    if any(len(name) % 2 for name in pool):
        raise ValueError("повреждена таблица L2GameDataName")
    return pool


def encode_name_pool(pool: list[bytes]) -> bytes:
    return b"".join((_UINT.pack(len(pool)), *(_UINT.pack(len(name)) + name for name in pool), _FOOTER))


def _item_rows(data: bytes) -> tuple[dict, bytes]:
    reader = _Reader(data)
    count = reader.count(56)
    rows = {}
    for _ in range(count):
        item_id, name = _ITEM.unpack(reader.read(_ITEM.size))
        if item_id in rows:
            raise ValueError("повторный ID в ItemName")
        rows[item_id] = (name, reader.string(), reader.string(), reader.read(46))
    extra = reader.offset
    reader.read(reader.count(5, compact=True) * 5)
    if reader.count(11) != count:
        raise ValueError("неподдерживаемая структура ItemName")
    reader.read(count * 11)
    reader.finish()
    return rows, data[extra:]


def translate_item_names(baseline: bytes, russian: bytes, pool: list[bytes], russian_pool: list[bytes]) -> bytes:
    base, tail = _item_rows(baseline)
    donor, _ = _item_rows(russian)
    if any(row[0] >= len(russian_pool) for row in donor.values()) or any(row[0] >= len(pool) for row in base.values()):
        raise ValueError("индексы ItemName не совпадают с таблицей L2GameDataName")
    by_name = {value: index for index, value in reversed(list(enumerate(pool)))}
    result = bytearray(baseline[:4])
    for item_id, (index, label, description, fields) in base.items():
        translated = donor.get(item_id)
        if translated:
            name, ru_label, _, _ = translated
            value = russian_pool[name]
            if value != pool[index] and _CYRILLIC.search(value.decode("utf-16-le")):
                index = by_name.setdefault(value, len(pool))
                if index == len(pool):
                    pool.append(value)
            if label[0] != ru_label[0] and _CYRILLIC.search(ru_label[0]):
                label = ru_label
        result.extend(_ITEM.pack(item_id, index))
        result.extend(label[1])
        result.extend(description[1])
        result.extend(fields)
    return bytes(result) + tail
