#!/usr/bin/env python3
"""Send one line-delimited command to the app and print the reply.

  python tools/ctl.py '{"cmd":"ping"}'
  python tools/ctl.py '{"cmd":"status"}'
  python tools/ctl.py '{"cmd":"ask","q":"打开蓝牙"}'
"""
import json
import sys

from common import cmd

if __name__ == "__main__":
    print(json.dumps(cmd(json.loads(sys.argv[1])), ensure_ascii=False))
