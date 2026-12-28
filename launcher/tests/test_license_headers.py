# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""В каждом нашем файле кода — авторство и лицензия (tools/license_headers.py)."""
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import license_headers  # noqa: E402


class LicenseHeadersTest(unittest.TestCase):
    def test_every_file_is_signed(self):
        bare = [n for n in license_headers.ours() if (ROOT / n).is_file() and not license_headers.signed((ROOT / n).read_bytes())]
        self.assertEqual(bare, [], "дописать: python -X utf8 tools/license_headers.py --write")

    def test_right_license(self):
        self.assertEqual(license_headers.license_of("phantoms/core/java/A.java"), "GPL-3.0-or-later")
        self.assertEqual(license_headers.license_of("launcher/l2hub/api.py"), "PolyForm-Noncommercial-1.0.0")

    def test_keeps_newlines_bom_and_first_lines(self):
        crlf = license_headers.with_header("a/A.java", b"package a;\r\nclass A {}\r\n")
        self.assertEqual(crlf.count(b"\n"), crlf.count(b"\r\n"))
        self.assertTrue(crlf.endswith(b"package a;\r\nclass A {}\r\n"))
        bom = license_headers.with_header("a.ps1", b"\xef\xbb\xbfparam()\n")
        self.assertTrue(bom.startswith(b"\xef\xbb\xbf# L2Hub"))
        script = license_headers.with_header("a.py", b"#!/usr/bin/env python\n# -*- coding: utf-8 -*-\nprint()\n")
        self.assertTrue(script.startswith(b"#!/usr/bin/env python\n# -*- coding: utf-8 -*-\n# L2Hub"))
        self.assertTrue(license_headers.signed(script))


if __name__ == "__main__":
    unittest.main()
