#!/usr/bin/env python3
"""Unit tests for pack_qjs.py against official KW333_MI watchface files."""

import os
import struct
import tempfile
import unittest
from pathlib import Path

from pack_qjs import align_and_sign, crc32_mpeg2, pack_directory, verify_signed_bytes, verify_zip

_SAMPLE_DIR = Path(os.environ.get("MERIDIAN_SAMPLE_WF_DIR", ""))
WF01_ROOT = _SAMPLE_DIR / "wf01/dyn/dynamic_app" if _SAMPLE_DIR.as_posix() != "." else Path("/nonexistent")


class TestPackQjs(unittest.TestCase):
    @unittest.skipUnless(WF01_ROOT.is_dir(), "Optional stock watchface sample not present")
    def test_official_jw_main_js_crc(self):
        p = WF01_ROOT / "qjs_wf/JW_KHMI033301/JW_KHMI033301_main.js"
        ok, expected, actual = verify_signed_bytes(p.read_bytes())
        self.assertTrue(ok)
        self.assertEqual(expected, 0xBE36FCB5)
        self.assertEqual(actual, 0xBE36FCB5)

    @unittest.skipUnless(WF01_ROOT.is_dir(), "Optional stock watchface sample not present")
    def test_official_aod_main_js_crc(self):
        p = WF01_ROOT / "qjs_aod/AOD_KHMI033301/AOD_KHMI033301_main.js"
        ok, expected, actual = verify_signed_bytes(p.read_bytes())
        self.assertTrue(ok)
        self.assertEqual(expected, 0x5ED8400E)
        self.assertEqual(actual, 0x5ED8400E)

    @unittest.skipUnless(WF01_ROOT.is_dir(), "Optional stock watchface sample not present")
    def test_official_img0_bin_crc(self):
        p = WF01_ROOT / "qjs_wf/JW_KHMI033301/JW_KHMI033301_img0.bin"
        ok, expected, actual = verify_signed_bytes(p.read_bytes())
        self.assertTrue(ok)
        self.assertEqual(expected, 0xEFA88A24)
        self.assertEqual(actual, 0xEFA88A24)

    @unittest.skipUnless((_SAMPLE_DIR / "wf01_st.zip").is_file(), "Optional stock watchface zip not present")
    def test_official_zip_verifies(self):
        z = _SAMPLE_DIR / "wf01_st.zip"
        ok, errs = verify_zip(z)
        self.assertTrue(ok, f"Unexpected errors: {errs}")

    def test_js_padding_and_repack_roundtrip(self):
        raw = b'console.log("hi");'  # 18 bytes -> needs 2 spaces
        signed = align_and_sign(raw, is_js=True)
        self.assertEqual(len(signed), 24)
        self.assertEqual(signed[18:20], b"  ")
        ok, expected, actual = verify_signed_bytes(signed)
        self.assertTrue(ok)
        self.assertEqual(expected, actual)

    def test_bin_padding_uses_nul(self):
        raw = b"\x01\x02\x03"
        signed = align_and_sign(raw, is_js=False)
        self.assertEqual(len(signed), 8)
        self.assertEqual(signed[3:4], b"\x00")
        ok, _, _ = verify_signed_bytes(signed)
        self.assertTrue(ok)

    def test_pack_directory_and_verify(self):
        with tempfile.TemporaryDirectory() as td:
            src = Path(td) / "src"
            src.mkdir()
            (src / "MeridianDash_main.js").write_text('import * as lv from "lv"\n', encoding="utf-8")
            (src / "MeridianDash_bg.bin").write_bytes(b"\x10\x20\x30\x40\x50")
            out_zip = Path(td) / "MeridianDash.zip"
            manifest = pack_directory(src, "MeridianDash", out_zip, kind="qjs_wf")
            self.assertEqual(len(manifest), 2)
            ok, errs = verify_zip(out_zip)
            self.assertTrue(ok, f"Errors: {errs}")


if __name__ == "__main__":
    unittest.main()
