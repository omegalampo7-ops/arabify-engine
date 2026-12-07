#!/usr/bin/env python3
"""Regression tests for the narrowly scoped emulator ANR recovery policy."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from anr_dialog_recovery import wait_button_center  # noqa: E402


def hierarchy(*, package="android", title="System UI isn't responding", wait_id="android:id/aerr_wait", wait_enabled="true", wait_clickable="true", bounds="[71,1247][1009,1379]"):
    return f'''<?xml version="1.0"?>
<hierarchy rotation="0">
  <node index="0" class="android.widget.FrameLayout" package="{package}">
    <node index="0" text="{title}" resource-id="android:id/alertTitle" class="android.widget.TextView" package="android" />
    <node index="1" text="Close app" resource-id="android:id/aerr_close" class="android.widget.Button" package="android" clickable="true" enabled="true" bounds="[71,1115][1009,1247]" />
    <node index="2" text="Wait" resource-id="{wait_id}" class="android.widget.Button" package="android" clickable="{wait_clickable}" enabled="{wait_enabled}" bounds="{bounds}" />
  </node>
</hierarchy>'''


class AnrDialogRecoveryTest(unittest.TestCase):
    def test_finds_only_wait_button_in_english_system_dialog(self):
        self.assertEqual(wait_button_center(hierarchy()), (540, 1313))

    def test_finds_wait_button_in_arabic_system_dialog(self):
        xml = hierarchy(title="واجهة مستخدم النظام لا يستجيب")
        self.assertEqual(wait_button_center(xml), (540, 1313))

    def test_rejects_non_system_root_even_if_it_contains_wait_id(self):
        self.assertIsNone(wait_button_center(hierarchy(package="com.omega.arabify")))

    def test_rejects_dialog_without_anr_title(self):
        self.assertIsNone(wait_button_center(hierarchy(title="Install update?")))

    def test_rejects_close_button_as_a_substitute_for_wait(self):
        self.assertIsNone(wait_button_center(hierarchy(wait_id="android:id/aerr_close")))

    def test_rejects_disabled_wait_button(self):
        self.assertIsNone(wait_button_center(hierarchy(wait_enabled="false")))

    def test_rejects_non_clickable_wait_button(self):
        self.assertIsNone(wait_button_center(hierarchy(wait_clickable="false")))

    def test_rejects_malformed_bounds(self):
        self.assertIsNone(wait_button_center(hierarchy(bounds="0,0,10,10")))

    def test_rejects_inverted_bounds(self):
        self.assertIsNone(wait_button_center(hierarchy(bounds="[10,10][10,9]")))

    def test_rejects_malformed_xml(self):
        self.assertIsNone(wait_button_center("<hierarchy><node"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
