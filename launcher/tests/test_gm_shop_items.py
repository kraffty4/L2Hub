# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""GM-магазин. Имена проверяем на локальных данных после наложения патчей.

L2HUB_TEST_SERVERS указывает на каталог исходников хроник. Для дополнительной
сверки с клиентом можно задать L2HUB_TEST_ITEM_NAMES_CT26_HIGHFIVE (или другой
идентификатор хроники в верхнем регистре) — путь к полной таблице TSV в UTF-8,
номер в первом столбце, отображаемое имя в последнем. Таблицы в git не кладём.
"""
import os
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch

from l2hub import gmshop

ROOT = Path(__file__).resolve().parents[2]
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
CHRONICLES = ("ct26_highfive", "interlude", "epilogue")
LIST = 50039017


def goods(data):
    for path in (data / "multisell").rglob("*.xml"):
        root = ET.parse(path).getroot()
        if "50010" in {(n.text or "").strip() for n in root.findall("npcs/npc")}:
            for item in root.findall("item/production"):
                yield int(item.attrib["id"]), path.name
    for path in (data / "buylists").rglob("*.xml"):
        if path.stem.isdigit() and 9000 <= int(path.stem) <= 9999:
            for item in ET.parse(path).findall("item"):
                yield int(item.attrib["id"]), path.name


def client_names(cid):
    path = os.environ.get("L2HUB_TEST_ITEM_NAMES_" + cid.upper())
    if not path:
        return None
    names = {}
    for line in Path(path).read_text(encoding="utf-8-sig").splitlines():
        fields = line.split("\t")
        if len(fields) >= 2 and fields[0].isdigit():
            names[int(fields[0])] = fields[-1]
    return names


def nameless(sales, templates, client):
    # Имя на экране берётся из клиента. Пустое имя в серверном XML само по себе не приговор.
    names = templates if client is None else client
    return sorted((i, f) for i, f in sales if i not in templates or names.get(i, "").strip() in ("", "0"))


class GmShopTest(unittest.TestCase):
    def test_client_names_take_precedence(self):
        sales = [(i, "shop.xml") for i in range(1, 5)]
        templates = {1: "", 2: "0", 3: "Staff", 4: "Hammer"}
        client = {1: "Посох", 2: "Молот", 3: " 0 "}
        self.assertEqual(nameless(sales, templates, client), sales[2:])
        self.assertEqual(nameless(sales, templates, None), sales[:2])

    def test_goods_have_names(self):
        for cid in (*CHRONICLES, "classic_tales", "ess_crow"):
            with self.subTest(chronicle=cid):
                data = next((SERVERS / cid).glob("L2J_Mobius*/dist/game/data"), None)
                if data is None:
                    self.skipTest(f"Нужны исходники {cid} с патчами, см. L2HUB_TEST_SERVERS")
                templates = {}
                for path in (data / "stats/items").rglob("*.xml"):
                    for item in ET.parse(path).findall("item"):
                        templates[int(item.attrib["id"])] = item.get("name", "")
                sales = set(goods(data))
                self.assertTrue({"50039017.xml", "0009017.xml"} <= {f for _, f in sales})
                if cid in CHRONICLES:
                    self.assertTrue({(7825, "50039017.xml"), (7825, "0009017.xml")} <= sales)
                    self.assertIn(749, templates, "Шаблон нужен для вещей в инвентаре")
                self.assertNotIn(749, {i for i, _ in sales})
                self.assertEqual(nameless(sales, templates, client_names(cid)), [])

    def test_saved_price_for_removed_item(self):
        for cid in CHRONICLES:
            with self.subTest(chronicle=cid), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                profile = {"id": cid}
                relative = Path(f"game/data/multisell/custom/{LIST}.xml")
                source, server = root / "src", root / "server"
                path = source / "dist" / relative
                path.parent.mkdir(parents=True)
                path.write_bytes(
                    b'<list><npcs><npc>50010</npc></npcs>'
                    b'<item><ingredient id="57" count="495500"/><production id="183" count="1"/></item>'
                    b'<item><ingredient id="57" count="495500"/><production id="7825" count="1"/></item></list>'
                )
                with (
                    patch.object(gmshop.paths, "DATA", root / "data"),
                    patch.object(gmshop, "_source", return_value=source),
                    patch.object(gmshop.catalog, "server_dir", return_value=server),
                ):
                    prices = {str(LIST): {"749x1": 12, "7825x1": 345000}}
                    gmshop._write_layer(cid, {"prices": prices, "applied": [LIST]})
                    warnings = []
                    for written in (1, 0):
                        result = gmshop.apply(profile, warnings.append)
                        self.assertEqual(result, {"written": written, "missing": [f"{LIST}: 749x1"]})
                        self.assertIn("749x1", warnings[-1])
                    self.assertEqual(gmshop.read_layer(cid)["prices"], prices)
                    self.assertEqual((server / relative).read_bytes(), b"345000".join(path.read_bytes().rsplit(b"495500", 1)))
                    rows = gmshop.rows(profile, [LIST], only="edited")["rows"]
                    self.assertEqual([(r["item"], r["price"]) for r in rows], [(7825, 345000)])
