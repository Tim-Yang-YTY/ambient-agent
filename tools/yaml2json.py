#!/usr/bin/env python3
"""Convert PhoneGo execution-map YAML into the JSON shape the app reads.

The app only needs `package`, `app`, and each screen's `id` and `elements`
(`text`, `aliases`, `leads_to`, `semantic_type`). PhoneGo's iOS pixel centres,
`found_at_scroll`, `fixed`, `screen_macros` and `common_tasks` are deliberately
dropped: the phone reads its own accessibility tree and never taps by coordinate.

Usage:
  python tools/yaml2json.py third_party/phonego/app_maps/*.yaml \
      third_party/phonego/android_settings.yaml
  python tools/yaml2json.py --out /tmp/maps third_party/phonego/app_maps/*.yaml
"""
import argparse
import json
import os
import sys

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def convert(doc):
    screens = []
    for screen in doc.get("screens") or []:
        elements = []
        for e in screen.get("elements") or []:
            elements.append({
                "text": e.get("text", ""),
                "aliases": e.get("aliases") or [],
                "leads_to": e.get("leads_to"),
                "semantic_type": e.get("semantic_type"),
            })
        screens.append({"id": screen.get("id", ""), "elements": elements})
    return {
        "package": doc.get("package", ""),
        "app": doc.get("app", ""),
        "screens": screens,
    }


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--out", default=os.path.join(ROOT, "app", "src", "main", "assets", "maps"))
    ap.add_argument("maps", nargs="+", help="PhoneGo YAML map files")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    for path in args.maps:
        with open(path, encoding="utf-8") as f:
            doc = yaml.safe_load(f)
        if not isinstance(doc, dict):
            print(f"skip (not a map): {path}", file=sys.stderr)
            continue
        out = convert(doc)
        pkg = out["package"] or os.path.splitext(os.path.basename(path))[0]
        dest = os.path.join(args.out, pkg + ".json")
        with open(dest, "w", encoding="utf-8") as f:
            json.dump(out, f, ensure_ascii=False, indent=1)
        print(f"{path} -> {dest} ({len(out['screens'])} screens)")


if __name__ == "__main__":
    main()
