# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Список пешек для окна, доски и счёта: кого называть нельзя, того в нём нет."""
import unittest

try:
    from .test_hunter_market_chat import method, run_java
except ImportError:
    from test_hunter_market_chat import method, run_java


class HunterListsTest(unittest.TestCase):
    def test_views(self):
        run_java(self, MODEL.replace("/*code*/", method("HunterManager", "public List<HunterView> views()")))


MODEL = r"""
class Player {final String name; Player(String name){this.name=name;} String getName(){return name;}}
class Hunter {final String template; Hunter(String template){this.template=template;}}
class HunterView {final Player player; HunterView(Hunter hunter,Player player,long now){this.player=player;}}
class PhantomManager {
    static final PhantomManager ONE=new PhantomManager();
    static PhantomManager getInstance(){return ONE;}
    Player getPhantom(String template){return template.equals("away")?null:new Player(template);}
    boolean isSecret(Player player){return player.name.equals("quiet");}
}
class Check {
    static final Map<String,Hunter> _hunters=new LinkedHashMap<>();
    /*code*/
    public static void main(String[] args) {
        for(String name : List.of("Kozodoy","quiet","away","Romantik")) _hunters.put(name,new Hunter(name));
        assert new Check().views().stream().map(view->view.player.name).toList().equals(List.of("Kozodoy","Romantik")) : "в списке лишний или пропал свой";
    }
}
"""

if __name__ == "__main__":
    unittest.main()
