"""Личный лимит напарников Essence доступен независимо от пилота."""

import unittest

from l2hub import builder, modes, servers


KEY = "PhantomCompanionsPerPlayer"
LEGACY_TITLE = "Напарников в одни руки"


def helper_control(profile):
    page = next(page for page in modes.pages(profile) if page["id"] == "helpers")
    return [(sub["file"], entry[1:]) for sub in page["subs"] for entry in sub.get("keys", []) if entry[0] == KEY]


class EssenceCompanionQuotaSettingsCheck(unittest.TestCase):
    def test_pilot_flag_and_personal_quota(self):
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
                chronicle = profile.get("chronicle", profile["id"])
                control = [LEGACY_TITLE]
                if chronicle == "ess_crow":
                    control.extend([None, None, {"min": 0, "max": 4, "step": 1}])
                self.assertEqual(helper_control(profile), [("PhantomParty.ini", control)])

    def test_essence_default_quota(self):
        path = "game/config/Custom/PhantomParty.ini"
        original = {path: b"PhantomCompanionsPerPlayer = 0\r\n"}
        expected = {path: b"PhantomCompanionsPerPlayer = 2\r\n"}
        self.assertEqual(builder.chronicle_configs("ess_crow", original), expected)


if __name__ == "__main__":
    unittest.main()
