"""Does desktop mode damage the phone's own launcher? Compares both ways of showing a home."""
import subprocess, time, re, base64, sys
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True); return (r.stdout + r.stderr).decode(errors="replace")
def sh(c): return adb("shell", c)
def tops():
    out = {}; d = None
    for l in sh("dumpsys activity activities").splitlines():
        m = re.match(r"\s*Display #(\d+)", l)
        if m: d = m[1]; out.setdefault(d, [])
        m = re.search(r"\* Hist\s+#\d+: ActivityRecord\{\S+ \S+ (\S+)", l)
        if m and d: out[d].append(m[1])
    return out
def shot(n, disp=None):
    sh("screencap -p /sdcard/s.png"); adb("pull", "/sdcard/s.png", f"{n}.png")
    subprocess.run(["convert", f"{n}.png", "-resize", "300x", "-quality", "55", f"{n}.jpg"])
    print(f"SHOT {n} " + base64.b64encode(open(f"{n}.jpg", "rb").read()).decode())
def state(tag):
    sh("input keyevent 224"); time.sleep(1); sh("wm dismiss-keyguard"); time.sleep(2)
    print("STATE", tag, "activities", tops())
    sh("am start -W -n com.android.settings/.Settings"); time.sleep(3)
    sh("input keyevent 187"); time.sleep(4)
    print("STATE", tag, "after RECENTS focus0:", [l.strip() for l in sh("dumpsys window displays").splitlines() if "mCurrentFocus" in l or "mFocusedApp" in l]); shot(tag + "_recents")
    sh("input keyevent 3"); time.sleep(4)
    print("STATE", tag, "after HOME focus:", [l.strip() for l in sh("dumpsys window displays").splitlines() if "mCurrentFocus" in l]); shot(tag + "_home")
sh("settings put global hide_error_dialogs 1"); time.sleep(5)
print("SECONDARY_HOME", sh("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.SECONDARY_HOME"))
apk = sh("pm path dev.silas.appstream.helper").strip().split("package:")[-1]
fails = []
def check(ok, m):
    print(("PASS " if ok else "FAIL ") + m); ok or fails.append(m)
HOME, DESK = "NexusLauncherActivity", "SecondaryDisplayLauncher"
def focus(): return " ".join(l for l in sh("dumpsys window displays").splitlines() if "mCurrentFocus" in l)
def phone_ok(tag):
    sh("input keyevent 224"); time.sleep(1); sh("wm dismiss-keyguard"); time.sleep(2)
    for key, name in ((187, "Recents"), (3, "Home")):
        sh("am start -W -n com.android.settings/.Settings"); time.sleep(3)
        sh(f"input -d 0 keyevent {key}"); time.sleep(4)
        check(HOME in focus(), f"{tag}: {name} works on the phone")
sh("input keyevent 3"); time.sleep(20)   # let a cold emulator settle
phone_ok("before")
p = subprocess.Popen(["adb", "shell", f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.Main --mode=desktop --w=1280 --h=720 --dpi=160 --port=8080"], stdout=open("engine.log", "w"), stderr=subprocess.STDOUT)
time.sleep(15)
disp = re.search(r"display id (\d+)", open("engine.log").read())[1]
top = lambda: (tops().get(disp) or ["none"])[0]
check(DESK in top(), f"desktop launcher is on the virtual display ({top()})")
sh(f"am start -W --display {disp} -n com.android.settings/.Settings"); time.sleep(3)
check("Settings" in top(), "an app opens on the desktop")
sh(f"input -d {disp} keyevent 3"); time.sleep(4)
check(DESK in top(), f"Home key brings the desktop launcher back ({top()})")
phone_ok("while streaming")
check(DESK in str(tops().get(disp)), "desktop launcher still there after using the phone")
sh("pkill -f 'helper.[M]ain'"); time.sleep(4); p.kill()
phone_ok("after stopping")
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
