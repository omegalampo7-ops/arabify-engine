#!/usr/bin/env python3
"""Emit public GitHub check-run annotations for JUnit failures.

CI logs and artifacts need the repo login to view, but ::error workflow
commands surface as annotations on the public check-run page. After a
test step fails, this converts each JUnit failure/error into one
annotation with the test name and its message, so the cause is visible
without any credentials. Text is capped and stripped of control bytes;
no file contents or screenshots are ever emitted (repo privacy rule).
"""
import glob
import sys
import xml.etree.ElementTree as ET

MAX_ANNOTATIONS = 20
MAX_MESSAGE = 400


def clean(text: str) -> str:
    if not text:
        return ""
    text = " ".join(text.split())
    return "".join(c if 0x20 <= ord(c) < 0x7F or ord(c) > 0x9F else "?" for c in text)


def main() -> int:
    emitted = 0
    for path in sorted(glob.glob("app/build/test-results/testDebugUnitTest/*.xml")):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            for failure in list(case):
                if failure.tag not in ("failure", "error"):
                    continue
                if emitted >= MAX_ANNOTATIONS:
                    print(f"::warning::more than {MAX_ANNOTATIONS} failures; rest omitted")
                    return 0
                test = f"{case.get('classname', '')}.{case.get('name', '')}"
                message = clean(failure.get("message") or "")[:MAX_MESSAGE]
                body = clean((failure.text or "").strip().splitlines()[0] if failure.text else "")
                line = f"{test}: {message}"
                if body and body not in message:
                    line += f" | {body[:MAX_MESSAGE]}"
                print(f"::error::{line}")
                emitted += 1
    if emitted == 0:
        print("::warning::test step failed but no JUnit failure was found to annotate")
    return 0


if __name__ == "__main__":
    sys.exit(main())
