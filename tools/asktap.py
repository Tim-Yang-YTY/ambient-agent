#!/usr/bin/env python3
"""Ask one request, then tap the first control the guide points at.

  python tools/asktap.py "把字体调大" [seconds]
"""
import sys

from flow import run

if __name__ == "__main__":
    q = sys.argv[1]
    secs = float(sys.argv[2]) if len(sys.argv) > 2 else 7.0
    run(q, 1, secs)
