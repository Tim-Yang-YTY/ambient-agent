"""Shared plumbing for the phone test tools.

The control socket (9301) and event socket (9300) live on the phone's loopback.
Forward them to the computer first:

  adb forward tcp:19301 tcp:9301
  adb forward tcp:19300 tcp:9300
  adb shell cat /sdcard/Android/data/app.balltracker/files/tracker/control-token > tools/token.txt

Environment overrides:
  PHONE             device serial (optional; needed when several are attached)
  ADB               adb executable (default: adb on PATH)
  BALL_CMD_PORT     host port forwarded to 9301 (default 19301)
  BALL_EV_PORT      host port forwarded to 9300 (default 19300)
  BALL_TOKEN        control token (otherwise tools/token.txt)
"""
import json
import os
import re
import socket
import subprocess
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ADB = os.environ.get("ADB", "adb")
SERIAL = os.environ.get("PHONE", "")
CMD_PORT = int(os.environ.get("BALL_CMD_PORT", "19301"))
EV_PORT = int(os.environ.get("BALL_EV_PORT", "19300"))
TOKEN_FILE = os.environ.get("BALL_TOKEN_FILE", os.path.join(HERE, "token.txt"))

WANT = {
    "ask.begin", "guidance.ask", "guidance.intent", "guidance.recipe", "plan.shown",
    "guidance.app", "guidance.scroll", "guidance.note", "guidance.shown",
    "guidance.done", "guidance.clear", "decision.ask", "decision.model",
    "decision.action", "decision.failed", "guidance.expired", "screen",
}


def token():
    t = os.environ.get("BALL_TOKEN", "").strip()
    if t:
        return t
    with open(TOKEN_FILE, encoding="utf-8") as f:
        return f.read().strip()


def adb(*args, timeout=30):
    prefix = [ADB] + (["-s", SERIAL] if SERIAL else [])
    return subprocess.run([*prefix, *args], capture_output=True, timeout=timeout)


def cmd(obj):
    body = dict(obj)
    body["token"] = token()
    s = socket.create_connection(("127.0.0.1", CMD_PORT), timeout=8)
    s.sendall((json.dumps(body, ensure_ascii=False) + "\n").encode())
    line = s.makefile("rb").readline()
    s.close()
    return json.loads(line)


def focus_pkg():
    out = adb("shell", "dumpsys", "window").stdout.decode("utf-8", "replace")
    m = re.search(r"mCurrentFocus=Window\{\S+ u0 ([\w.]+)/", out)
    if m:
        return m.group(1)
    # Some system surfaces have no package in the focus line.
    m = re.search(r"mCurrentFocus=Window\{\S+ u0 ([\w.]+)\}", out)
    return m.group(1) if m else ""


def wait_focus(pkg, timeout=8.0):
    end = time.time() + timeout
    while time.time() < end:
        if pkg in focus_pkg():
            return True
        time.sleep(0.3)
    return False


def tap(x, y):
    adb("shell", "input", "tap", str(x), str(y))


def swipe(direction):
    vectors = {
        "down": ("660", "2200", "660", "700"),
        "up": ("660", "700", "660", "2200"),
        "left": ("1100", "1500", "200", "1500"),
        "right": ("200", "1500", "1100", "1500"),
    }
    adb("shell", "input", "swipe", *vectors.get(direction, vectors["down"]), "350")


def stream(seconds, on_event):
    """Read the event socket for `seconds`; call on_event(dict) for guidance events."""
    s = socket.create_connection(("127.0.0.1", EV_PORT), timeout=2)
    s.settimeout(0.2)
    buf = b""
    end = time.time() + seconds
    while time.time() < end:
        try:
            buf += s.recv(65536)
        except socket.timeout:
            continue
        while b"\n" in buf:
            line, buf = buf.split(b"\n", 1)
            try:
                e = json.loads(line)
            except Exception:
                continue
            if e.get("kind") in WANT:
                on_event(e)
    s.close()


def brief(e, t0):
    keep = ("label", "msg", "ms", "reason", "id", "hops", "bounds", "label_chars",
            "chars", "action", "dir", "down", "pkg", "app", "home")
    extra = {k: e[k] for k in keep if k in e}
    return f"{e.get('t', 0) - t0:6d} {e.get('kind'):16s} {extra}"
