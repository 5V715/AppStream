"""Runs on a CI emulator: proves the pairing fields are visible, tappable and accept typing."""
import re, subprocess, sys, time, base64
import xml.etree.ElementTree as ET
PKG = "dev.silas.appstream.helper"
fails = []
def adb(*a, raw=False):
    r = subprocess.run(["adb", *a], capture_output=True)
    return r.stdout if raw else (r.stdout + r.stderr).decode(errors="replace")
def nodes():
    for _ in range(8):
        adb("shell", "uiautomator", "dump", "/sdcard/u.xml")
        x = adb("exec-out", "cat", "/sdcard/u.xml", raw=True)
        try:
            out = []
            for n in ET.fromstring(x).iter("node"):
                b = list(map(int, re.findall(r"-?\d+", n.get("bounds"))))
                out.append(dict(text=n.get("text"), hint=n.get("hint") or "", cls=n.get("class").split(".")[-1], pkg=n.get("package"), id=n.get("resource-id"), b=b))
            if any(n["pkg"] == PKG for n in out): return out
        except ET.ParseError: pass
        time.sleep(3)
    return []
def shot(name):
    adb("shell", "screencap", "-p", "/sdcard/s.png"); adb("pull", "/sdcard/s.png", f"{name}.png")
    subprocess.run(["convert", f"{name}.png", "-resize", "360x", "-quality", "60", f"{name}.jpg"])
    print(f"SHOT {name} " + base64.b64encode(open(f"{name}.jpg", "rb").read()).decode())
def show(ns):
    for n in ns:
        if n["pkg"] == PKG and (n["text"] or n["hint"] or n["cls"] == "EditText"): print("NODE", n["cls"], repr(n["text"]), repr(n["hint"]), n["b"])
def check(ok, msg):
    print(("PASS " if ok else "FAIL ") + msg)
    if not ok: fails.append(msg)

print(adb("shell", "dumpsys", "package", PKG).split("requested permissions:")[-1].split("install permissions:")[0])
adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "1")
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.SpikeActivity"); time.sleep(6)
ns = nodes(); show(ns); shot("start")
title = [n for n in ns if n["text"] == "AppStream" and n["pkg"] == PKG]
bar = max([n["b"][3] for n in title] or [0])
for key, value in (("pairing port", "41234"), ("pairing code", "123456")):
    ns = nodes()
    f = [n for n in ns if n["cls"] == "EditText" and key in (n["text"] + n["hint"]).lower()]
    check(bool(f), f"'{key}' field exists on screen")
    if not f: continue
    b = f[0]["b"]
    check(b[1] >= bar, f"'{key}' top {b[1]} is below title bar bottom {bar}")
    adb("shell", "input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2)); time.sleep(3)
    adb("shell", "input", "text", value); time.sleep(2)
    check(any(n["text"] == value for n in nodes()), f"typing into '{key}' works")
shot("typed")

# --- real pairing + engine start against the emulator's own wireless debugging ---
def allnodes():
    adb("shell", "uiautomator", "dump", "/sdcard/u.xml")
    try:
        return [(n.get("text") or n.get("content-desc") or "", list(map(int, re.findall(r"-?\d+", n.get("bounds")))), n.get("resource-id")) for n in ET.fromstring(adb("exec-out", "cat", "/sdcard/u.xml", raw=True)).iter("node")]
    except ET.ParseError: return []
def tap(pattern, tries=6):
    for _ in range(tries):
        for t, b, i in allnodes():
            if re.search(pattern, t, re.I) or re.search(pattern, i or ""):
                adb("shell", "input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2)); time.sleep(3); return True
        time.sleep(2)
    print("TAPMISS", pattern, [t for t, _, _ in allnodes() if t][:40]); return False
adb("shell", "input", "keyevent", "4"); time.sleep(2)
adb("shell", "settings", "put", "global", "development_settings_enabled", "1")
tap("^Pair using a notification$"); shot("settings")
check("Enter code" in adb("shell", "dumpsys", "notification", "--noredact"), "code-entry notification is posted")
tap("^Wireless debugging$"); tap("^(Use wireless debugging|switch_text|Off)$|main_switch"); tap("^Allow$", 3); time.sleep(3)
tap("^Pair device with pairing code$"); shot("dialog")
code = next((m[0] for t, _, _ in allnodes() for m in [re.fullmatch(r"\d{6}", t.strip())] if m), None)
print("CODE", code); check(bool(code), "system pairing dialog shows a code")
if code:
    adb("shell", "cmd", "statusbar", "expand-notifications"); time.sleep(3)
    ns = allnodes()
    if not any(t == "Enter code" for t, _, _ in ns):   # collapsed on Android 17: use its arrow
        y = next((b[1] for t, b, _ in ns if t == "AppStream pairing"), 0)
        arrow = [b for t, b, _ in ns if t == "Expand" and abs(b[1] - y) < 60]; print("ARROW", y, arrow)
        if arrow: b = arrow[0]; adb("shell", "input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2)); time.sleep(3)
    if not tap("^Enter code$", 2): shot("shade")
    adb("shell", "input", "text", code); time.sleep(2); shot("reply")
    tap("remote_input_send", 3); time.sleep(12); shot("paired")
    log = adb("logcat", "-d", "-s", "AppStreamSpike:*")
    check("PAIR OK" in log, "pairing through the notification succeeds")
    adb("shell", "cmd", "statusbar", "collapse")
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(4)
    pk = [n for n in nodes() if n["text"] == "com.duolingo"]
    adb("shell", "am", "force-stop", "com.android.settings")
    tap("^Full desktop"); tap("^Start streaming$"); time.sleep(40)
    log = adb("logcat", "-d", "-s", "AppStreamSpike:*")
    check("CONNECT OK" in log, "app connects to its own phone without a typed port")
    log += adb("shell", "cat", "/data/local/tmp/appstream.log"); print("ENGINELOG", len(re.findall("watchdog", log)), "watchdog lines")
    check("ALL STEPS PASSED" in log, "engine starts from the app")
    adb("shell", "input", "keyevent", "26"); time.sleep(2); adb("shell", "input", "keyevent", "224"); adb("shell", "wm", "dismiss-keyguard"); time.sleep(3)
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(4)
    running = lambda: adb("shell", "pgrep", "-f", "'helper.[M]ain'").split()
    first = running(); check(bool(first), "engine is still running before Stop")
    tap("^Start streaming$"); time.sleep(20); second = running()
    check(bool(second) and not set(first) & set(second), f"Start again replaces the old engine {first} -> {second}")
    adb("shell", "input", "keyevent", "26"); time.sleep(2); adb("shell", "input", "keyevent", "224"); adb("shell", "wm", "dismiss-keyguard"); time.sleep(3)
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(4)
    shot("run"); tap("^Stop streaming$"); time.sleep(6)
    panel = lambda: (re.findall(r"powerMode=(\w+)", adb("shell", "dumpsys", "SurfaceFlinger")) or ["?"])[0]
    check(panel() == "On", "phone screen is on after Stop")
    check(not running(), "Stop button ends the engine")
if code:
    tap("^Start streaming$"); time.sleep(20)
    check(panel() == "Off" and bool(running()), "streaming again, screen dark")
    beats = lambda: adb("shell", "grep", "-c", "watchdog", "/data/local/tmp/appstream.log").strip()
    adb("shell", "am", "force-stop", PKG); time.sleep(4); a = beats(); time.sleep(8); b = beats()
    check(bool(running()) and a != b, f"stream survives Android killing the app ({a} -> {b})")
    adb("shell", "pkill", "-f", "'helper.[M]ain'"); time.sleep(5)
    check(panel() == "On", "phone screen comes back when the engine dies") ; pass
check("android.permission.INTERNET" in adb("shell", "dumpsys", "package", PKG), "app holds INTERNET")
print(adb("logcat", "-d", "-s", "AndroidRuntime:E", "AppStreamSpike:*"))
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
