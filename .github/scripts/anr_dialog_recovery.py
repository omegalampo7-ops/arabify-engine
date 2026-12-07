#!/usr/bin/env python3
"""Find a safe, explicit Wait button on Android's system ANR dialog only."""
from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

_ANR_PHRASES = ("isn't responding", "is not responding", "لا يستجيب")
_BOUNDS = re.compile(r"^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$")


def wait_button_center(xml_text: str) -> tuple[int, int] | None:
    """Return the center of android:id/aerr_wait, never the Close button."""
    try:
        hierarchy = ET.fromstring(xml_text)
    except ET.ParseError:
        return None
    if hierarchy.tag != "hierarchy":
        return None

    root = next((node for node in hierarchy if node.tag == "node"), None)
    if root is None or root.get("package") != "android":
        return None

    title = next(
        (
            node
            for node in root.iter("node")
            if node.get("package") == "android"
            and node.get("resource-id") == "android:id/alertTitle"
        ),
        None,
    )
    if title is None:
        return None
    title_text = " ".join(title.get("text", "").casefold().split())
    if not any(phrase in title_text for phrase in _ANR_PHRASES):
        return None

    wait_button = next(
        (
            node
            for node in root.iter("node")
            if node.get("package") == "android"
            and node.get("resource-id") == "android:id/aerr_wait"
            and node.get("class") == "android.widget.Button"
            and node.get("clickable") == "true"
            and node.get("enabled") == "true"
        ),
        None,
    )
    if wait_button is None:
        return None

    match = _BOUNDS.fullmatch(wait_button.get("bounds", ""))
    if match is None:
        return None
    left, top, right, bottom = (int(value) for value in match.groups())
    if right <= left or bottom <= top:
        return None
    return ((left + right) // 2, (top + bottom) // 2)


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("usage: anr_dialog_recovery.py <uiautomator-hierarchy.xml>", file=sys.stderr)
        return 2
    try:
        xml_text = Path(argv[1]).read_text(encoding="utf-8")
    except OSError as error:
        print(f"cannot read accessibility hierarchy: {error}", file=sys.stderr)
        return 2
    center = wait_button_center(xml_text)
    if center is None:
        return 1
    print(f"{center[0]} {center[1]}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
