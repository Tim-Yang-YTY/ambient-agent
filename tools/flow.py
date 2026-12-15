#!/usr/bin/env python3
"""Ask one request, then play the person: tap each pointed control, follow scrolls,
start the plan card, and print every guidance event with millisecond deltas.

  python tools/flow.py "打开深色模式" [max_taps] [seconds]

This is a test harness, not the product: the product never taps anything.
"""
import sys
import time

from common import brief, cmd, stream, swipe, tap


def run(q, max_taps=3, secs=12.0):
    cmd({"cmd": "clear"})
    reply = cmd({"cmd": "ask", "q": q})
    if not reply.get("ok"):
        cmd({"cmd": "panel_hide"})
        time.sleep(0.6)
        cmd({"cmd": "ask", "q": q})
    state = {"t0": 0, "taps": 0}

    def on(e):
        t = e.get("t", 0)
        if not state["t0"]:
            state["t0"] = t
        print(brief(e, state["t0"]), flush=True)
        b = e.get("bounds")
        if e["kind"] == "guidance.shown" and state["taps"] < max_taps and b:
            state["taps"] += 1
            time.sleep(0.9)
            x, y = b[0] + b[2] // 2, b[1] + b[3] // 2
            print(f"        tap ({x},{y}) on {e.get('label', '?')}", flush=True)
            tap(x, y)
        elif e["kind"] == "guidance.scroll":
            time.sleep(0.7)
            d = e.get("dir") or ("down" if e.get("down") else "up")
            print(f"        swipe {d}", flush=True)
            swipe(d)
        elif e["kind"] == "plan.shown":
            time.sleep(0.6)
            cmd({"cmd": "plan_start"})

    stream(secs, on)


if __name__ == "__main__":
    q = sys.argv[1]
    taps = int(sys.argv[2]) if len(sys.argv) > 2 else 3
    seconds = float(sys.argv[3]) if len(sys.argv) > 3 else 12.0
    run(q, taps, seconds)
