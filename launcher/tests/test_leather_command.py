# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Игрок сам подтверждает заказ в мастерской. Проверяем окно, смену цели и срок вместе с журналом."""
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile
import unittest


CRAFT = runpy.run_path(str(Path(__file__).with_name("test_craft_orders.py")))
ROOT, JAVA = CRAFT["ROOT"], CRAFT["JAVA"]


class LeatherCommandTest(unittest.TestCase):
    def test_order_window(self):
        paths = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            paths.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((p / "bin" / exe for p in paths if (p / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        command = (JAVA / "PhantomLeatherCommand.java").read_text(encoding="utf8")
        # В одном исходнике Java вложенный тип и статический переводчик доступны по полному имени.
        command = re.sub(r"\bStage\b", "PhantomCraftOrders.Stage", command[command.index("final class "):])
        command = re.sub(r"\btr\(", "Lang.tr(", command)
        translations = (JAVA / "PhantomText.java").read_text(encoding="utf8")
        lines = re.findall(r'Lang.tr\("([^"]+)"\)', command)
        self.assertGreaterEqual(len(lines), 12)
        dictionary = []
        for line in lines:
            match = re.search(r'EN.put\("' + re.escape(line) + r'", "([^"]+)"\);', translations)
            self.assertIsNotNone(match, line)
            dictionary.append(match[0])
        src = CRAFT["java_source"]()
        src = src.replace("class Player {", "class Player {" + CLIENT)
        src = src.replace("class PhantomCompat {", 'class PhantomCompat { static String BUTTON_BACK="b", BUTTON_FORE="f";')
        src = src.replace('System.out.println("OK");', SCENARIOS)
        src += command + HANDLERS.replace("/* переводы */", "\n".join(dictionary))
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "Orders.java"
            path.write_text(src, encoding="utf8")
            r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=60)
            self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace"))
            self.assertIn(b"window OK", r.stdout)


CLIENT = """
    String message="", html="";
    Object target;
    int messages;
    Object getTarget(){return target;}
    void sendMessage(String s){message=s;messages++;}
    void sendPacket(NpcHtmlMessage h){html=h.text();}
"""
HANDLERS = """
record NpcHtmlMessage(String text) {}
class Lang {
    static boolean english;
    static final Map<String,String> EN = new HashMap<>();
    static { /* переводы */ }
    static String tr(String text) { return english ? EN.get(text) : text; }
}
interface IVoicedCommandHandler {
    boolean onCommand(String command, Player player, String params);
    String[] getCommandList();
}
class VoicedCommandHandler {
    static VoicedCommandHandler instance=new VoicedCommandHandler();
    static VoicedCommandHandler getInstance(){return instance;}
    IVoicedCommandHandler current;
    void registerHandler(IVoicedCommandHandler h){ assert current==null;current=h; }
    IVoicedCommandHandler getHandler(String c){return current;}
}
"""
SCENARIOS = r"""
    reset(6);
    // Команда есть, только когда включены оба ключа.
    PhantomHuntersConfig.HUNTER_CRAFT_ORDERS=false;
    PhantomLeatherCommand.register();
    PhantomHuntersConfig.HUNTER_CRAFT_ORDERS=true;
    PhantomHuntersConfig.HUNTER_LEATHER_COMMAND=false;
    PhantomLeatherCommand.register();
    assert VoicedCommandHandler.instance.current==null;
    PhantomHuntersConfig.HUNTER_LEATHER_COMMAND=true;
    PhantomLeatherCommand.register();
    PhantomLeatherCommand.register();
    var cmd=VoicedCommandHandler.instance.current;
    assert !cmd.onCommand("leather",a,"order 2");
    a.phantom=false;
    b.type=PrivateStoreType.MANUFACTURE;
    cmd.onCommand("leather",a,null);
    assert !a.html.contains("order 2");
    a.target=b;
    cmd.onCommand("leather",a,"");
    assert a.html.contains("Заказать за 100") && a.html.contains(".leather order 2");
    assert token().isEmpty() && a.getAdena()==1000;
    cmd.onCommand("leather",a,"order 1");
    a.target=null;cmd.onCommand("leather",a,"order 2");
    a.target=b;b.type=PrivateStoreType.NONE;
    cmd.onCommand("leather",a,"order 2");
    assert token().isEmpty() && a.getAdena()==1000;
    b.type=PrivateStoreType.MANUFACTURE;
    Lang.english=true;
    cmd.onCommand("leather",a,"order 2");
    String reference=token();
    assert !reference.isEmpty() && a.html.contains(".leather cancel "+reference);
    cmd.onCommand("leather",a,"order 2");
    cmd.onCommand("leather",a,"cancel obsolete");
    assert token().equals(reference) && a.getAdena()==900 && a.html.contains("100 adena reserved");
    cmd.onCommand("leather",a,"cancel "+reference);
    cmd.onCommand("leather",a,"cancel "+reference);
    totals(1000,1000,6,0,30);
    assert a.html.contains("cancelled") && !a.html.contains(".leather order ");
    reset(6);a.phantom=false;a.target=b;b.type=PrivateStoreType.MANUFACTURE;
    cmd.onCommand("leather",a,"order 2");
    PhantomLeatherCommand.check(a,now+10000);
    PhantomLeatherCommand.check(a,now+20000);
    totals(900,1100,0,1,20);
    assert a.message.contains("Leather is");
    reset(5);a.phantom=false;a.target=b;b.type=PrivateStoreType.MANUFACTURE;
    cmd.onCommand("leather",a,"order 2");
    restart();a.phantom=false;
    PhantomLeatherCommand.check(a,now+2*HOUR);
    assert a.message.contains("expired") && a.getAdena()==1000;
    reset(5);a.phantom=false;a.target=b;b.type=PrivateStoreType.MANUFACTURE;
    cmd.onCommand("leather",a,"order 2");
    PhantomHuntersConfig.HUNTER_LEATHER_COMMAND=false;
    cmd.onCommand("leather",a,"");
    assert a.message.contains("are off") && a.getAdena()==900;
    PhantomLeatherCommand.check(a,now+100);
    assert a.message.contains("cancelled") && a.getAdena()==1000 && token().isEmpty();
    PhantomHuntersConfig.HUNTER_LEATHER_COMMAND=true;

    // Обрыв посреди расчёта: первый же проход закрывает запись, сообщает один раз, через час можно заказать снова.
    for (String point : List.of("DEBIT","HELD","CRAFT","db-1-1867","DELIVERY","PAYMENT")) {
        reset(6);a.phantom=false;a.target=b;b.type=PrivateStoreType.MANUFACTURE;
        if (!Set.of("DEBIT","HELD").contains(point)) cmd.onCommand("leather",a,"order 2");
        DatabaseFactory.stop=point;
        try {
            if (token().isEmpty()) cmd.onCommand("leather",a,"order 2");
            else PhantomLeatherCommand.check(a,now+10000);
            throw new AssertionError(point);
        } catch (DatabaseFactory.PowerLoss expected) {
        } finally { DatabaseFactory.stop=null; }
        assert PhantomCompat.open==0 : point;
        restart();a.phantom=false;a.target=b;b.type=PrivateStoreType.MANUFACTURE;
        for (int i=1; i<4; i++) PhantomLeatherCommand.check(a,now+10000*i);
        assert a.messages==1 : point + " " + a.messages;
        assert !PhantomCraftOrders.pending(a);
        assert a.getAdena()+b.getAdena()<=2000 && a.n(1867)+6*a.n(1882)<=6;
        cmd.onCommand("leather",a,"");
        assert a.html.contains(point.equals("HELD") ? "Leather is" : "was interrupted") && a.html.contains("one hour after");
        assert !a.html.contains(".leather order ");
        a.value=a.value.replaceFirst("^(\\w+:1:2:)\\d+", "$1"+(now-1)); DatabaseFactory.vars.put(1,a.value);
        cmd.onCommand("leather",a,"");
        assert a.html.contains(".leather order 2") : point;
    }
    // База недоступна при закрытии: без сообщения на каждый проход.
    reset(6);a.phantom=false;
    DatabaseFactory.vars.put(1,"CRAFT:1:2:"+(now+HOUR)+":1:"+UUID.randomUUID());
    restart();a.phantom=false;
    DatabaseFactory.dropWrite=true;
    for (int i=0; i<3; i++) PhantomLeatherCommand.check(a,now);
    assert a.messages<=1;
    // Чужая и повреждённая запись: ни сообщений, ни движения.
    for (String bad : List.of("HELD:bad","HELD:1:2:"+(now+HOUR)+":0:"+UUID.randomUUID())) {
        reset(6);DatabaseFactory.vars.put(1,bad);restart();a.phantom=false;
        PhantomLeatherCommand.check(a,now);
        assert a.messages==0 && a.getAdena()==1000 && a.value.equals(bad);
    }
    System.out.println("window OK");
"""
