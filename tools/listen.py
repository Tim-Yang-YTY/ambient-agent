#!/usr/bin/env python3
"""Print guidance events for N seconds; optionally tap a point after a delay.

  python tools/listen.py [seconds] [x y delay]
"""
import sys
import threading
import time

from common import brief, stream, tap


def main():
    secs = float(sys.argv[1]) if len(sys.argv) > 1 else 5
    if len(sys.argv) >= 5:
        x, y, delay = int(sys.argv[2]), int(sys.argv[3]), float(sys.argv[4])
        threading.Timer(delay, lambda: tap(x, y)).start()
    state = {"t0": 0}

    def on(e):
        t = e.get("t", 0)
        if not state["t0"]:
            state["t0"] = t
        print(brief(e, state["t0"]), flush=True)

    stream(secs, on)


if __name__ == "__main__":
    main()
