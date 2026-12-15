#!/usr/bin/env python3
"""Print the visible labels of the current phone screen (or launch an app first).

  python tools/uidump.py                 # current screen
  python tools/uidump.py com.android.settings --wait=2
"""
import re
import sys
import time

from common import adb


def dump_xml():
    adb("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml")
    return adb("exec-out", "cat", "/data/local/tmp/ui.xml").stdout.decode("utf-8", "replace")


def labels(xml):
    out = []
    for m in re.finditer(r'<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        text = (m.group(1)
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", '"').replace("&#10;", " ").strip())
        if text:
            out.append((text, [int(m.group(i)) for i in range(2, 6)]))
    return out


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    wait = 2.0
    for a in sys.argv[1:]:
        if a.startswith("--wait"):
            wait = float(a.split("=", 1)[1]) if "=" in a else 2.0
    if args:
        adb("shell", "monkey", "-p", args[0], "-c", "android.intent.category.LAUNCHER", "1")
        time.sleep(wait)
    for text, b in labels(dump_xml()):
        print(f"{text} | [{b[0]},{b[1]}][{b[2]},{b[3]}]")
