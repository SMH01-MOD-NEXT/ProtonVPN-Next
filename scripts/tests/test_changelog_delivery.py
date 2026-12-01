#!/usr/bin/env python3
"""Changelog is never truncated; Telegram gets a .txt file when it is over the caption limit."""
from pathlib import Path
import importlib
import os
import sys
import types
import unittest
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))


def stub_modules():
    telethon = types.ModuleType("telethon")
    telethon.TelegramClient = object
    sessions = types.ModuleType("telethon.sessions")
    sessions.StringSession = str
    google = types.ModuleType("google")
    genai = types.ModuleType("google.generativeai")
    genai.configure = lambda **_: None
    google.generativeai = genai
    return {"telethon": telethon, "telethon.sessions": sessions,
            "google": google, "google.generativeai": genai}


class ChangelogDeliveryTest(unittest.TestCase):
    def setUp(self):
        patcher = mock.patch.dict(sys.modules, stub_modules())
        patcher.start()
        self.addCleanup(patcher.stop)
        for name in ("upload_telegram", "generate_ai_changelog"):
            sys.modules.pop(name, None)
        self.upload = importlib.import_module("upload_telegram")
        self.generate = importlib.import_module("generate_ai_changelog")

    def test_caption_limit_boundary(self):
        self.assertTrue(self.upload.changelog_fits_caption("x" * 1000))
        self.assertFalse(self.upload.changelog_fits_caption("x" * 1001))

    def test_file_name_is_sanitised(self):
        self.assertEqual(self.upload.changelog_file_name("1.2.3-beta.1"), "changelog-1.2.3-beta.1.txt")
        self.assertEqual(self.upload.changelog_file_name("v1/2 3"), "changelog-v1_2_3.txt")
        self.assertEqual(self.upload.changelog_file_name(None), "changelog-unknown.txt")

    def test_long_caption_stays_short(self):
        caption = self.upload.long_changelog_caption("1.2.3-beta.1", "STABLESTANDARD", "RELEASE",
                                                     "changelog-1.2.3-beta.1.txt")
        self.assertLess(len(caption), self.upload.CAPTION_LIMIT)

    def test_generated_changelog_is_not_truncated(self):
        long_text = "- change\n" * 500
        model = mock.Mock()
        model.generate_content.return_value = types.SimpleNamespace(text=long_text)
        self.generate.GEMINI_API_KEY = "test"
        self.generate.genai.GenerativeModel = lambda _name: model
        with mock.patch.dict(os.environ, {"CHANGELOG_PROMPT": "Release [TAG]"}):
            self.assertEqual(self.generate.generate_changelog("- a (abc)"), long_text.strip())

    def test_fallbacks_keep_full_history(self):
        history = "- commit\n" * 300
        self.generate.GEMINI_API_KEY = "test"
        self.generate.genai.GenerativeModel = lambda _name: mock.Mock()
        with mock.patch.dict(os.environ, {}, clear=True):
            self.assertIn(history, self.generate.generate_changelog(history))


if __name__ == "__main__":
    unittest.main()
