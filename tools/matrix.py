#!/usr/bin/env python3
"""20+ scenarios across Settings and apps, run on the connected phone.

A pass means every expected step was pointed at, in order, and the first feedback
arrived. Latency and the path (route / scroll / model) are recorded so a failure can
be attributed instead of guessed.

  python tools/matrix.py                 # all scenarios
  python tools/matrix.py set-bt set-font # a subset

Writes tools/runs/matrix-<stamp>.json. The harness taps the phone, not the product:
the product itself never taps.
"""
import json
import os
import sys
import threading
import time

from common import adb, cmd, focus_pkg, stream, swipe, tap, wait_focus

SCEN = [
    # id, start, request, chain of acceptable targets per successive shown, max taps
    ("set-bt", "settings", "打开蓝牙", [["蓝牙"]], 1),
    ("set-wlan", "settings", "连Wi-Fi", [["WLAN"]], 1),
    ("set-bright", "settings", "把亮度调低", [["显示和亮度"], ["亮度"]], 2),
    ("set-font", "settings", "把字体调大", [["显示和亮度"], ["字体与显示大小", "字体设置"]], 2),
    ("set-dark", "settings", "打开深色模式", [["显示和亮度"], ["深色", "深色模式"]], 2),
    ("set-battery", "settings", "查看电池", [["电池"]], 1),
    ("set-storage", "settings", "清理存储空间", [["存储"]], 1),
    ("set-lock", "settings", "设置锁屏密码", [["生物识别和密码", "安全和隐私"]], 1),
    ("set-update", "settings", "系统更新", [["系统和更新"]], 1),
    ("set-about", "settings", "我的手机型号", [["关于手机"]], 1),
    ("clock-alarm", "home", "定个闹钟", [["时钟"], ["闹钟"]], 2),
    ("clock-timer", "home", "开计时器", [["时钟"], ["计时器"]], 2),
    ("gallery", "home", "看相册", [["图库"], ["相册", "照片"]], 2),
    ("camera", "home", "拍照", [["相机"], ["拍照", "相机"]], 2),
    ("taobao-search", "home", "淘宝搜耳机", [["淘宝"], ["搜索"]], 2),
    ("jd-search", "home", "京东搜手机", [["京东"], ["搜索"]], 2),
    ("meituan-takeout", "home", "美团点外卖", [["美团", "美团外卖"], ["外卖", "搜索"]], 2),
    ("weibo-post", "home", "发微博", [["微博"], ["发布", "+", "写微博"]], 2),
    ("xhs-search", "home", "小红书搜口红", [["小红书"], ["搜索"]], 2),
    ("wechat-msg", "home", "发微信消息", [["微信"], ["搜索", "通讯录"]], 2),
    ("douyin-search", "home", "抖音搜视频", [["抖音"], ["搜索"]], 2),
    ("bili-search", "home", "b站搜视频", [["哔哩哔哩", "b站"], ["搜索"]], 2),
]


def start(kind):
    cmd({"cmd": "clear"})
    cmd({"cmd": "panel_hide"})
    if "app.balltracker" in focus_pkg():
        adb("shell", "input", "keyevent", "4")
        time.sleep(0.4)
    if kind == "settings":
        adb("shell", "am", "force-stop", "com.android.settings")
        time.sleep(0.4)
        adb("shell", "am", "start", "-n", "com.android.settings/.HWSettings")
        wait_focus("com.android.settings", 6)
        time.sleep(1.4)
        return
    # Home: leave the app, collapse the shade, and stand on the launcher's main page.
    adb("shell", "cmd", "statusbar", "collapse")
    time.sleep(0.3)
    adb("shell", "input", "keyevent", "3")
    time.sleep(0.8)
    if "hiboard" in focus_pkg():
        adb("shell", "input", "keyevent", "3")
        time.sleep(0.8)
    for _ in range(3):
        p = focus_pkg()
        if "systemui" in p or "NotificationShade" in p:
            adb("shell", "cmd", "statusbar", "collapse")
            time.sleep(0.4)
            adb("shell", "input", "keyevent", "3")
            time.sleep(0.7)
        else:
            break


def run_one(sid, kind, q, chain, max_taps, secs=16.0):
    start(kind)
    state = {"t0": 0, "first": None, "taps": 0, "matched": 0, "shown": [], "events": []}

    def on(e):
        t = e.get("t", 0)
        k = e["kind"]
        if k == "ask.begin" and not state["t0"]:
            state["t0"] = t
        if not state["t0"] or state.get("wrong") or state["matched"] >= len(chain):
            return
        state["events"].append(e)
        if k == "guidance.shown":
            if state["first"] is None:
                state["first"] = t
            label = e.get("label", "")
            source = e.get("source", "local")
            state["shown"].append({"t": t - state["t0"], "label": label,
                                   "bounds": e.get("bounds"), "source": source})
            # Never tap an unexpected control or the final target.
            detour = source == "detour" and label in ("回到首页", "返回首页", "首页")
            if not detour:
                if label not in chain[state["matched"]]:
                    state["wrong"] = True
                    return
                state["matched"] += 1
            b = e.get("bounds")
            if state["matched"] < len(chain) and state["taps"] < max_taps and b:
                state["taps"] += 1
                time.sleep(0.35)
                tap(b[0] + b[2] // 2, b[1] + b[3] // 2)
        elif k == "guidance.scroll":
            time.sleep(0.7)
            swipe(e.get("dir") or ("down" if e.get("down") else "up"))
        elif k == "plan.shown":
            time.sleep(0.6)
            cmd({"cmd": "plan_start"})

    th = threading.Thread(target=stream, args=(secs, on), daemon=True)
    th.start()
    time.sleep(0.25)
    reply = cmd({"cmd": "ask", "q": q})
    if not reply.get("ok"):
        cmd({"cmd": "panel_hide"})
        time.sleep(0.6)
        cmd({"cmd": "ask", "q": q})
    th.join(secs + 3)

    ev = state["events"]
    model = [e for e in ev if e["kind"] in ("decision.model", "decision.action", "decision.failed")]
    routed = [e for e in ev if e["kind"] == "guidance.intent"]
    notes = [e.get("msg", "") for e in ev if e["kind"] == "guidance.note" and e.get("msg")]
    latency = (state["first"] - state["t0"]) if state["first"] else None
    ok = state["matched"] >= len(chain)
    if ok:
        reason = "ok"
    elif state["shown"]:
        reason = f"wrong target @{state['matched'] + 1}: {state['shown'][-1]['label']}"
    elif notes:
        reason = f"no target; last note: {notes[-1]}"
    else:
        reason = "no guidance"
    return {
        "id": sid, "q": q, "ok": ok, "reason": reason, "latency_ms": latency,
        "shown": state["shown"], "path": "model" if model else ("scroll" if any(e["kind"] == "guidance.scroll" for e in ev) else ("route" if routed else "local")),
        "scrolls": sum(1 for e in ev if e["kind"] == "guidance.scroll"),
        "decision_ms": ([e.get("ms") for e in model if e.get("ms")] or [None])[-1],
        "notes": notes[-3:], "expected": chain,
    }


def main():
    only = set(sys.argv[1:])
    out = []
    for sid, kind, q, chain, taps in SCEN:
        if only and sid not in only:
            continue
        print(f"--- {sid}: {q}", flush=True)
        try:
            r = run_one(sid, kind, q, chain, taps)
        except Exception as e:
            r = {"id": sid, "q": q, "ok": False, "reason": f"harness: {e}", "latency_ms": None,
                 "shown": [], "path": "?", "scrolls": 0, "decision_ms": None, "notes": [],
                 "expected": chain}
        print(json.dumps(r, ensure_ascii=False), flush=True)
        out.append(r)
    runs = os.path.join(os.path.dirname(__file__), "runs")
    os.makedirs(runs, exist_ok=True)
    path = os.path.join(runs, f"matrix-{time.strftime('%Y%m%d-%H%M%S')}.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=1)
    total = len(out)
    good = sum(1 for r in out if r["ok"])
    lats = [r["latency_ms"] for r in out if r["latency_ms"] is not None]
    print(f"saved {path}")
    print(f"PASS {good}/{total}; median first feedback "
          f"{sorted(lats)[len(lats) // 2] if lats else '-'} ms")


if __name__ == "__main__":
    main()
