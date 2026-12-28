# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отключение света посреди записи: новое содержимое ложится на диск раньше, чем получает имя прежнего файла."""
import os
import re
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import paths

try:
    from .test_free_buffs import java
except ImportError:
    from test_free_buffs import java

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
# Файлы, которые у мира в одном экземпляре: потерял — восстановить неоткуда.
ONLY_COPY = ("PersonalCompanionNames", "PersonalCompanionPool", "PersonalNamePool", "PersonalSavedParty", "PhantomLegends", "PhantomMarketMemory", "PhantomRepute",
             "PhantomScarcity")


class PowerLoss(unittest.TestCase):
    def test_server_writes_the_only_copies_through_one_door(self):
        for name in ONLY_COPY:
            with self.subTest(name):
                code = (CORE / f"{name}.java").read_text(encoding="utf-8")
                self.assertIn("PhantomFiles.replace(", code)
                self.assertNotRegex(code, r"Files\.move\(|Files\.write(String)?\(|newBufferedWriter\(")
        chronicle = (ROOT / "patches/ct26_highfive/0793-chronicle-survives-power-loss.patch").read_text(encoding="utf-8")
        self.assertIn("PhantomFiles.replace(FILE, sb);", chronicle)
        door = (CORE / "PhantomFiles.java").read_text(encoding="utf-8")
        self.assertLess(door.index("out.force(true)"), door.index("Files.move("))
        horde = (ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom/PhantomHorde.java").read_text(encoding="utf-8")
        self.assertLess(horde.index("getFD().sync()"), horde.index("Files.move(temp, FILE"))

    def test_replace_keeps_the_text(self):
        """Настоящий класс: новая папка, замена длинного коротким, список строк и свойства читаются обратно."""
        code = re.sub(r"(?m)^package .*$", "", (CORE / "PhantomFiles.java").read_text(encoding="utf-8")).replace("public final class PhantomFiles", "final class PhantomFiles")
        imports = "\n".join(re.findall(r"(?m)^import .*;$", code))
        code = re.sub(r"(?m)^import .*;$", "", code)
        java("Power", imports + "\nimport java.util.List;\n" + code + """
public class Power{public static void main(String[] a)throws Exception{Path dir=Files.createTempDirectory("l2hub"),file=dir.resolve("deep/world.json");
PhantomFiles.replace(file,"летопись ".repeat(5000));assert Files.readString(file).length()==45000;PhantomFiles.replace(file,new StringBuilder("коротко"));assert Files.readString(file).equals("коротко");
PhantomFiles.replace(file,List.of("раз","два"));assert Files.readAllLines(file).equals(List.of("раз","два"));
Properties p=new Properties();p.setProperty("cat.id","7");p.setProperty("cat.name","Мурка");PhantomFiles.replace(file,p,"note");Properties q=new Properties();try(var r=Files.newBufferedReader(file)){q.load(r);}assert q.equals(p):q;
try(var left=Files.list(file.getParent())){assert left.count()==1:"временный файл остался";}}}
""")

    def test_launcher_settles_the_content_first(self):
        with tempfile.TemporaryDirectory() as tmp:
            new, old, order = Path(tmp) / "a.tmp", Path(tmp) / "a.json", []
            new.write_text("новое", encoding="utf-8")
            old.write_text("старое", encoding="utf-8")
            sync, move = os.fsync, os.replace
            with patch.object(os, "fsync", lambda fd: (order.append("диск"), sync(fd))), patch.object(os, "replace", lambda a, b: (order.append("имя"), move(a, b))):
                paths.swap_in(new, old)
            self.assertEqual((order, old.read_text(encoding="utf-8"), new.exists()), (["диск", "имя"], "новое", False))

    def test_backups_and_wipe_records_use_it(self):
        for name, times in (("backups", 2), ("wipe", 1), ("gmshop", 1), ("modes", 1), ("population", 1)):
            code = (ROOT / "launcher/l2hub" / f"{name}.py").read_text(encoding="utf-8")
            self.assertEqual(code.count("paths.swap_in("), times, name)


if __name__ == "__main__":
    unittest.main()
