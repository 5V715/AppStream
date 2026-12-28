import sys, subprocess, time, base64, struct, re, websocket
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True); return (r.stdout + r.stderr).decode(errors="replace")
def sh(c): return adb("shell", c)
def frame(name):
    data = b""
    try:
        ws = websocket.create_connection("ws://127.0.0.1:8080/stream", timeout=5); end = time.time() + 6; n = 0
        # nudge the picture so a static screen produces a frame
        while time.time() < end:
            if n % 3 == 0: ws.send(f"0,0.5,0.4"); ws.send("2,0.5,0.35"); ws.send("1,0.5,0.4")
            n += 1
            try: data += ws.recv()[9:]
            except websocket.WebSocketTimeoutException: pass
        ws.close()
    except Exception as e: print("WSERR", name, repr(e))
    open("f.h264", "wb").write(data)
    subprocess.run("rm -f f_*.jpg; ffmpeg -v error -y -i f.h264 -vf scale=640:-1 -q:v 7 f_%04d.jpg", shell=True)
    import glob; fs = sorted(glob.glob("f_*.jpg")); print("FRAMES", name, len(fs))
    if fs: print(f"SHOT {name} " + base64.b64encode(open(fs[-1], "rb").read()).decode())
def st(tag):
    d = sh("dumpsys activity activities"); w = sh("dumpsys window")
    print("LOCK", tag, "keyguard", set(re.findall(r"(?:mKeyguardShowing|isKeyguardShowing|showing)=\w+", d + w)), "wake", re.findall(r"mWakefulness=\w+", sh("dumpsys power"))[:1],
          "panel", re.findall(r"powerMode=\w+|mActiveMode.*?powerMode.*", sh("dumpsys SurfaceFlinger"))[:2], re.findall(r"mScreenState=\w+|mState=\w+", sh("dumpsys display"))[:4])
    print("LOCK", tag, "resumed", re.findall(r"(?:topResumedActivity|ResumedActivity)[:=] ?ActivityRecord\{\S+ \S+ (\S+)", d))
sh("settings put global hide_error_dialogs 1"); sh("locksettings set-pin 1234"); sh("settings put system screen_off_timeout 15000"); time.sleep(2)
apk = sh("pm path dev.silas.appstream.helper").strip().split("package:")[-1]; adb("forward", "tcp:8080", "tcp:8080")
fails = []
def check(ok, m):
    print(("PASS " if ok else "FAIL ") + m); ok or fails.append(m)
panel = lambda: (re.findall(r"powerMode=(\w+)", sh("dumpsys SurfaceFlinger")) or ["?"])[0]
locked = lambda: "isKeyguardShowing=true" in sh("dumpsys activity activities") + sh("dumpsys window")
def unlock():
    sh("input keyevent 224"); time.sleep(1); sh("wm dismiss-keyguard"); time.sleep(2); sh("input -d 0 text 1234"); sh("input -d 0 keyevent 66"); time.sleep(3)
def start():
    p = subprocess.Popen(["adb", "shell", f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.Main --mode=desktop --w=1280 --h=720 --dpi=160"], stdout=open("e.log", "w"), stderr=subprocess.STDOUT); time.sleep(12); return p
def stop(p):
    sh("pkill -f 'helper.[M]ain'"); time.sleep(2); p.kill(); print(sh(f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.PanelOn")); time.sleep(2)
unlock(); check(not locked(), "phone starts unlocked"); p = start()
check(panel() == "Off", "phone panel is dark while streaming"); check(not locked(), "phone is not locked")
ws = websocket.create_connection("ws://127.0.0.1:8080/stream", timeout=2); alive = True; end = time.time() + 40
while time.time() < end:
    try: ws.recv()
    except websocket.WebSocketTimeoutException: pass
    except Exception as e: alive = False; print(repr(e)); break
check(alive, "an idle viewer stays connected for 40 s")
check(panel() == "Off" and not locked(), "still dark and unlocked past the 15 s screen timeout"); frame("desktop")
stop(p); check(panel() == "On", "panel is back on after stopping")
p = start(); sh("input keyevent 26"); time.sleep(3); check(locked(), "power button still locks the phone")
sh("input keyevent 224"); time.sleep(3); check(panel() == "On", "waking the phone brings its screen back")
unlock(); check(panel() == "On" and not locked(), "phone can be unlocked during a stream"); frame("after_unlock")
sh("input keyevent 223"); time.sleep(3); stop(p); check(panel() == "Off", "a sleeping phone stays dark after stopping")
unlock(); check(panel() == "On", "and wakes normally")
print("ELOG", [l for l in open("e.log").read().splitlines() if "panel" in l or "FAIL" in l])
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
