# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Выбор проверок по ключам PhantomHunters.ini. Запуск из корня описан в docs/HUNTER_SCENARIOS.md."""
import argparse
from pathlib import Path
import sys
import unittest


MARKET = "test_scenario_scroll_market"
SCENARIOS = {
    "HunterEnchantStock": (MARKET, "test_scroll_stock"),
    "HunterEnchantResale": (MARKET, "test_scroll_stock"),
    "HunterRegularBuyers": (MARKET, "test_regular_buyers"),
    "HunterPromises": ("test_scenario_memory.MemoryScenarios.test_promise", "test_brain_party_promise"),
    "HunterLearningSourceTrust": ("test_scenario_memory.MemoryScenarios.test_source_trust", "test_learning_trust"),
    "HunterGuildTrial": ("test_scenario_guild_trial", "test_guild_resume"),
    "HunterClanWarSurrender": ("test_scenario_world.WorldScenarios.test_surrender_switch",
                               "test_clan_war_truce", "test_clan_war_resume"),
    "HunterTickBudget": ("test_scenario_world.WorldScenarios.test_gate_wave", "test_hunter_tick_budget",
                         "test_hunter_saves", "test_hunter_shutdown"),
    "HunterPathStates": ("test_hunter_path_states", "test_hunter_turn"),
    "HunterTownStops": ("test_town_stops",),
}


def main():
    parser = argparse.ArgumentParser(description="Сценарии охотников High Five. Без аргументов проверяются все ключи.")
    parser.add_argument("keys", metavar="ключ", nargs="*", help=", ".join(SCENARIOS))
    keys = list(dict.fromkeys(parser.parse_args().keys or SCENARIOS))
    unknown = [key for key in keys if key not in SCENARIOS]
    if unknown:
        parser.error("Неизвестные ключи — " + ", ".join(unknown))

    tests = Path(__file__).resolve().parent
    sys.path[:0] = [str(tests), str(tests.parent)]
    # Общая торговая цепочка запускается один раз, даже если выбраны все три её ключа.
    names = dict.fromkeys(name for key in keys for name in SCENARIOS[key])
    loader = unittest.TestLoader()
    suite = unittest.TestSuite()
    suite.addTests(loader.loadTestsFromName("test_scenario_world.WorldScenarios.test_defaults"))
    for name in names:
        checks = loader.loadTestsFromName(name)
        if not checks.countTestCases():
            parser.error("Нет проверок для " + name)
        suite.addTests(checks)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if not result.wasSuccessful() or result.skipped:
        print("Не все сценарии проверены. См. ошибки и пропуски выше.", file=sys.stderr)
        return 1
    print(f"Проверено ключей — {len(keys)}. " + ", ".join(keys))
    return 0


if __name__ == "__main__":
    sys.exit(main())
