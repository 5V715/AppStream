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
check("android.permission.INTERNET" in adb("shell", "dumpsys", "package", PKG), "app holds INTERNET")
print(adb("logcat", "-d", "-s", "AndroidRuntime:E", "AppStreamSpike:*"))
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
