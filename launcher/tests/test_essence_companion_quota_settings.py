"""Подпись общей квоты и сохранение старых настроек пилота Essence 542."""

import tempfile
import unittest
from pathlib import Path

from l2hub import configs, modes, servers


KEY = "PhantomCompanionsPerPlayer"
LEGACY_TITLE = "Напарников в одни руки"
PILOT_TITLE = "Напарников в пати"


def helper_control(profile):
    page = next(page for page in modes.pages(profile) if page["id"] == "helpers")
    return [(sub["file"], title) for sub in page["subs"] for key, title, *_ in sub.get("keys", []) if key == KEY]


class EssenceCompanionQuotaSettingsCheck(unittest.TestCase):
    def test_only_the_launchable_542_account_pilot_uses_the_party_title(self):
        essence = {"id": "ess_crow", "type": "mobius"}
        cases = [
            (essence, False),
            ({**essence, "companionWorker": True}, False),
            ({**essence, "accountCompanionPilot": "true"}, False),
            ({**essence, "accountCompanionPilot": True}, True),
            ({**essence, "type": "bundle", "bundle": next(iter(servers.bundle_kinds())), "accountCompanionPilot": True}, False),
            ({"id": "alternate", "chronicle": "ess_crow", "type": "mobius", "accountCompanionPilot": True}, False),
            ({"id": "ct26_highfive", "type": "mobius", "accountCompanionPilot": True}, False),
        ]
        for profile, enabled in cases:
            with self.subTest(profile=profile):
                self.assertEqual(servers.account_companion_pilot(profile), enabled)
                self.assertEqual(helper_control(profile), [("PhantomParty.ini", PILOT_TITLE if enabled else LEGACY_TITLE)])

    def test_pilot_edits_the_existing_ini_key_and_preserves_backup(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "game/config/Custom/PhantomParty.ini"
            path.parent.mkdir(parents=True)
            original = b"# preset\r\nPhantomCompanionsPerPlayer = 8\r\nPhantomPartyLootShare = True\r\n"
            path.write_bytes(original)
            essence = {"id": "ess_crow", "type": "mobius", "accountCompanionPilot": True}
            file, _ = helper_control(essence)[0]
            config = configs.parse_ini(path)
            keys = {key["key"]: key for section in config["sections"] for key in section["keys"]}
            self.assertEqual(keys[KEY]["value"], "8")
            configs.save_edits(root, root / "backups", [{"part": "game", "file": file, "key": KEY, "value": "0"}])
            self.assertEqual(path.read_bytes(), original.replace(b" = 8", b" = 0"))
            self.assertEqual(next((root / "backups").rglob(file)).read_bytes(), original)
            self.assertEqual(helper_control({**essence, "accountCompanionPilot": False}), [(file, LEGACY_TITLE)])
            self.assertEqual(path.read_bytes().count(KEY.encode()), 1)


if __name__ == "__main__":
    unittest.main()
