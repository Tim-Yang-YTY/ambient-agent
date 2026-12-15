#!/usr/bin/env python3
"""Ask one request and print the guidance events; no taps.

  python tools/asktest.py "打开蓝牙" [seconds]
"""
import sys

from flow import run

if __name__ == "__main__":
    q = sys.argv[1]
    secs = float(sys.argv[2]) if len(sys.argv) > 2 else 5.0
    run(q, 0, secs)
