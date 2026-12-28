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
state("baseline")
for home in ("none", "primary"):
    p = subprocess.Popen(["adb", "shell", f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.Main --mode=desktop --home={home} --w=1280 --h=720 --dpi=160 --port=8080"], stdout=open(f"{home}.log", "w"), stderr=subprocess.STDOUT)
    time.sleep(15); state(home)
    print("STATE", home, "end", tops())
    sh("pkill -f 'helper.[M]ain'"); time.sleep(4); p.kill(); state(home + "_stopped")
    print("ENGINE", home, [l for l in open(f"{home}.log").read().splitlines() if "STEP" in l or "FAIL" in l or "watchdog" in l][:9])
