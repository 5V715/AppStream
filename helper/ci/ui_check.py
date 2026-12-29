"""Runs on a CI emulator: proves the pairing fields are visible, tappable and accept typing."""
import os, re, subprocess, sys, time, base64
from engine import *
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
# A cold emulator may still show "Pixel Launcher isn't responding": wait it out.
for _ in range(8):
    adb("shell", "uiautomator", "dump", "/sdcard/u.xml")
    if "responding" not in adb("shell", "cat", "/sdcard/u.xml"): break
    m = re.search(r'text="Wait".*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', adb("shell", "cat", "/sdcard/u.xml"))
    if m: x1, y1, x2, y2 = map(int, m.groups()); adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
    time.sleep(10)
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.SpikeActivity"); time.sleep(6)
ns = nodes(); show(ns); shot("start")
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
HOW = os.environ.get("HOW", "guide"); vis = lambda p: any(re.search(p, t, re.I) for t, _, _ in allnodes())
adb("shell", "settings", "put", "global", "development_settings_enabled", "0")
tap("^Open the setup guide$"); shot("g1"); check(vis("^Turn on Developer options$"), "guide starts with Developer options when they are off")
# Android 17 reports "off" to every app even when they are on (this emulator image doesn't yet): 0 must not be a dead end.
tap("^They're already on, continue$"); check(vis("^Show the pairing code$"), "guide can be continued by hand when Android hides the setting"); time.sleep(3)
check(vis("^Show the pairing code$"), "and stays there"); shot("g1b")
for _ in range(3):
    if vis("^Developer options are off after all$"): break
    adb("shell", "input", "swipe", "540", "1900", "540", "700", "400"); time.sleep(2)
tap("^Developer options are off after all$"); check(vis("^Turn on Developer options$"), "and can go back")
adb("shell", "settings", "put", "global", "development_settings_enabled", "1"); time.sleep(3)
check(vis("^Show the pairing code$"), "guide moves on by itself once they are on"); shot("g2")
if HOW == "notification": tap("^Use a notification instead$")
else: tap("^Open Wireless debugging next")
time.sleep(4); shot("g3")
top = lambda: adb("shell", "dumpsys", "activity", "activities"); acts = top()
print("SPLIT", re.findall(r"mWindowingMode=(\S+)|windowingMode=(\S+)", acts)[:0], "multi-window" in acts, len(re.findall(r"mode=multi-window", acts)))
check("GuideActivity" in acts and "mode=multi-window" in acts, "Settings opens in split screen next to the guide") if HOW == "guide" else None
settings_top = lambda: adb("shell", "dumpsys activity activities | grep -m3 -E 'ResumedActivity'")
print("RESUMED", settings_top())
def focus(where):   # uiautomator reads the focused window only
    h = 2400; adb("shell", "input", "tap", "1050", str(int(h * where))); time.sleep(1.5)
dump = lambda: [t for t, _, _ in allnodes() if t]
print("AFTEROPEN", dump()[:30])
if not vis("Pair device with pairing code|^Use wireless debugging$"): tap("^Wireless debugging$", 2); print("DIRECT no")
else: print("DIRECT yes")
check(vis("^Use wireless debugging$|Pair device with pairing code|IP address"), "the button lands on the Wireless debugging page itself")
tap("^(Use wireless debugging|Off)$|main_switch"); tap("^Allow$", 3); time.sleep(4); shot("g4")
for _ in range(6):
    if any(t == "Pair device with pairing code" and (b[1] + b[3]) / 2 < 2150 for t, b, _ in allnodes()): break   # clear of the gesture bar
    y = 2000; adb("shell", "input", "swipe", "540", str(y), "540", str(y - 500), "400"); time.sleep(2)
print("BEFOREDIALOG", dump()[:30]); tap("^Pair device with pairing code$"); time.sleep(3); shot("dialog")
code = next((m[0] for t, _, _ in allnodes() for m in [re.fullmatch(r"\d{6}", t.strip())] if m), None)
print("CODE", code); check(bool(code), "system pairing dialog shows a code")
if code and HOW == "guide":
    time.sleep(3); adb("shell", "input", "tap", "540", "170"); time.sleep(2)     # into the guide, top half
    ns = allnodes(); print("GUIDE", [t for t, _, _ in ns if t][:40]); check(any(t == "Type the 6-digit code" for t, _, _ in ns), "guide notices the dialog and asks for the code"); shot("g5")
    keys = {t: b for t, b, _ in reversed(ns) if re.fullmatch(r"\d", t)}   # first match: the key, not the picture's marker; check(len(keys) == 10, f"all keys visible in split screen ({sorted(keys)})")
    wrong = "%06d" % ((int(code) + 1) % 1000000) if False else None
    for d in code:
        b = keys.get(d)
        if b: adb("shell", "input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2)); time.sleep(.4)
    time.sleep(7); shot("g6"); check(vis("^Paired$"), "typing the code pairs, no port needed"); check("PAIR OK" in adb("logcat", "-d", "-s", "AppStreamSpike:*"), "phone accepted the app")
    tap("^Continue$"); time.sleep(3)
    adb("shell", "am", "force-stop", "com.android.settings"); time.sleep(2)
if code and HOW == "notification":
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
if code:
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity", "-f", "0x14000000"); time.sleep(4)
    adb("shell", "am", "force-stop", "com.android.settings"); adb("forward", "tcp:8080", "tcp:8080")
    # uiautomator reads the focused display; touching the phone's own screen makes that the phone.
    phone = lambda: (adb("shell", "input", "-d", "0", "keyevent", "224"), adb("shell", "wm", "dismiss-keyguard"), time.sleep(1), adb("shell", "input", "-d", "0", "tap", "540", "185"), time.sleep(2))
    check(not vis("Open the setup guide") and vis("^1. Paired|^Paired, show"), "pairing folds away once paired")
    tap("^1. Paired|^Paired, show"); check(vis("Open the setup guide"), "and unfolds on tap"); tap("^1. Paired|^Paired, hide")
    def app_login(tag):
        """Read the code off the phone like a person would, log in, open the stream."""
        for _ in range(3):
            phone(); c = next((t.replace(" ", "") for t, _, _ in allnodes() if re.fullmatch(r"\d{3} \d{3}", t)), None)
            if c:
                st, ck, _ = login(c)
                if ck: n = picture(ck, tag); print("LOGIN", tag, n, "frames"); return ck if n else False
                print("LOGIN", tag, "refused", st, _[-300:])
            else: print("LOGIN", tag, "no code on screen", [t for t, _, _ in allnodes()][:25])
            time.sleep(20)
        return False
    panel_ = lambda: (re.findall(r"powerMode=(\w+)", adb("shell", "dumpsys", "SurfaceFlinger")) or ["?"])[0]
    # single app, chosen in the picker
    tap("^(App: .*|Choose an app)$"); shot("picker"); check(vis("^Calendar$|^Camera$|^Chrome$"), "picker lists installed apps")
    adb("shell", "input", "text", "Setti"); time.sleep(2); tap("^Settings$"); check(vis("^App: Settings$"), "picked app is selected")
    tap("^Start streaming$"); time.sleep(12); shot("code")
    ck = app_login("app"); check(bool(ck), "the code shown in the app logs the browser in and shows a picture"); time.sleep(6)
    if ck:
        ws = stream(ck); time.sleep(3); n = 0; ws.settimeout(1)
        def drain():
            c = 0; end = time.time() + 4
            while time.time() < end:
                try: ws.recv(); c += 1
                except websocket.WebSocketTimeoutException: pass
            return c
        drain()
        for m in ("0,0.5,0.8", "2,0.5,0.3", "1,0.5,0.3"): ws.send(m)
        n = drain(); ws.close(); check(n > 5, f"single app: scrolling still works with the phone locked ({n} new frames)"); picture(ck, "locked_app")
    check("com.android.settings" in adb("shell", "grep watchdog /data/local/tmp/appstream.log | tail -1"), "the picked app is the one streamed")
    if panel_() != "On": adb("shell", "input", "keyevent", "26"); time.sleep(3)
    print("APPMODE", "keyguard", re.findall(r"isKeyguardShowing=(\w+)", adb("shell", "dumpsys", "activity", "activities"))[:1])
    adb("shell", "input", "keyevent", "224"); adb("shell", "wm", "dismiss-keyguard"); time.sleep(3)
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(4)
    # full desktop
    adb("shell", "input", "keyevent", "26"); time.sleep(3)
    if panel_() != "On": adb("shell", "input", "keyevent", "26"); time.sleep(3)
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(3); phone(); tap("^Full desktop"); check(not vis("^App: "), "picker is hidden in desktop mode"); next_minute()
    tap("^Start streaming$"); time.sleep(12); adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(3); check(bool(app_login("desk")), "login works for the desktop"); time.sleep(25)
    log = adb("logcat", "-d", "-s", "AppStreamSpike:*")
    check("CONNECT OK" in log, "app connects to its own phone without a typed port")
    log += adb("shell", "cat", "/data/local/tmp/appstream.log"); print("ENGINELOG", len(re.findall("watchdog", log)), "watchdog lines")
    check("ALL STEPS PASSED" in log, "engine starts from the app")
    adb("shell", "input", "keyevent", "26"); time.sleep(2); adb("shell", "input", "keyevent", "224"); adb("shell", "wm", "dismiss-keyguard"); time.sleep(3)
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(4)
    running = lambda: adb("shell", "pgrep", "-f", "'helper.[M]ain'").split()
    phone(); first = running(); check(bool(first), "engine is still running before Stop")
    tap("^Start streaming$"); time.sleep(12); app_login("second"); time.sleep(5); second = running()
    check(bool(second) and not set(first) & set(second), f"Start again replaces the old engine {first} -> {second}")
    adb("shell", "input", "keyevent", "26"); time.sleep(2); adb("shell", "input", "keyevent", "224"); adb("shell", "wm", "dismiss-keyguard"); time.sleep(3)
    adb("shell", "am", "start", "-n", f"{PKG}/.SpikeActivity"); time.sleep(4)
    phone(); shot("run"); tap("^Stop streaming$"); time.sleep(6)
    panel = lambda: (re.findall(r"powerMode=(\w+)", adb("shell", "dumpsys", "SurfaceFlinger")) or ["?"])[0]
    check(panel() == "On", "phone screen is on after Stop")
    check(not running(), "Stop button ends the engine")
if code:
    phone(); check(vis("^Start streaming$") and not vis(r"^\d{3} \d{3}$"), "code disappears after Stop")
    tap("^Start streaming$"); time.sleep(12); app_login("third"); time.sleep(5)
    check(panel() == "Off" and bool(running()), "streaming again, screen dark")
    beats = lambda: adb("shell", "grep", "-c", "watchdog", "/data/local/tmp/appstream.log").strip()
    adb("shell", "am", "force-stop", PKG); time.sleep(4); a = beats(); time.sleep(8); b = beats()
    check(bool(running()) and a != b, f"stream survives Android killing the app ({a} -> {b})")
    adb("shell", "pkill", "-f", "'helper.[M]ain'"); time.sleep(5)
    check(panel() == "On", "phone screen comes back when the engine dies") ; pass
check("android.permission.INTERNET" in adb("shell", "dumpsys", "package", PKG), "app holds INTERNET")
print(adb("logcat", "-d", "-s", "AndroidRuntime:E", "AppStreamSpike:*"))
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
