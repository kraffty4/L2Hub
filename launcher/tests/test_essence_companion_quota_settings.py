# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""В Essence вместимость пати — единственный лимит напарников."""

import unittest

from l2hub import modes, servers


KEY = "PhantomCompanionsPerPlayer"
LEGACY_TITLE = "Напарников в одни руки"


def helper_control(profile):
    page = next(page for page in modes.pages(profile) if page["id"] == "helpers")
    return [(sub["file"], title) for sub in page["subs"] for key, title, *_ in sub.get("keys", []) if key == KEY]


class EssenceCompanionQuotaSettingsCheck(unittest.TestCase):
    def test_pilot_flag_and_essence_without_extra_quota(self):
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
                expected = [] if chronicle == "ess_crow" else [("PhantomParty.ini", LEGACY_TITLE)]
                self.assertEqual(helper_control(profile), expected)



if __name__ == "__main__":
    unittest.main()
