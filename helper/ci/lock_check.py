import faulthandler; faulthandler.dump_traceback_later(1200, exit=True)
import sys, subprocess, time, base64, re, websocket
from engine import *
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True); return (r.stdout + r.stderr).decode(errors="replace")
def sh(c): return adb("shell", c)
sh("settings put global hide_error_dialogs 1"); sh("locksettings set-pin 1234"); sh("settings put system screen_off_timeout 15000"); time.sleep(2)
apk = sh("pm path dev.silas.appstream.helper").strip().split("package:")[-1]; adb("forward", "tcp:8080", "tcp:8080")
fails = []
def check(ok, m):
    print(("PASS " if ok else "FAIL ") + m); ok or fails.append(m)
panel = lambda: (re.findall(r"powerMode=(\w+)", sh("dumpsys SurfaceFlinger")) or ["?"])[0]
locked = lambda: "isKeyguardShowing=true" in sh("dumpsys activity activities") + sh("dumpsys window")
def unlock():
    sh("input keyevent 224"); time.sleep(1); sh("wm dismiss-keyguard"); time.sleep(2); sh("input -d 0 text 1234"); sh("input -d 0 keyevent 66"); time.sleep(3)
def start(mode="--mode=desktop --w=1280 --h=720 --dpi=160"):
    p = subprocess.Popen(["adb", "shell", f"APPSTREAM_SECRET={SECRET} CLASSPATH={apk} app_process / dev.silas.appstream.helper.Main {mode}"], stdout=open("e.log", "w"), stderr=subprocess.STDOUT); time.sleep(9); return p
def stop(p):
    sh("pkill -f 'helper.[M]ain'"); time.sleep(2); p.kill(); print(sh(f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.PanelOn")); time.sleep(2)
unlock()
for _ in range(6):   # a cold emulator needs a while
    if not locked(): break
    time.sleep(10); unlock()
check(not locked(), "phone starts unlocked"); p = start()
check(panel() == "On", "screen stays on until someone logs in, so the code can be read")
# --- login ---
st, ck, t = http_("GET", "/"); check("6-digit code" in t and "<video" not in t, "without login only the login page is served")
check(http_("GET", "/session")[0] == 401, "session check says logged out")
def refused(**k):
    try: stream(**k).close(); return False
    except websocket.WebSocketBadStatusException as e: return e.status_code == 401
check(refused(cookie=None) and refused(cookie="appstream=" + "0" * 64), "stream refuses strangers and made-up sessions")
good = codes(); bad = "%06d" % ((int(good) + 1) % 1000000)
check(login(bad)[0] == 401, "wrong code is refused")
st, first, _ = login(good); check(st == 303 and first.startswith("appstream="), "right code logs in")
check("<video" in http_("GET", "/", cookie=first)[2], "logged-in browser gets the player")
check(refused(cookie=first, origin="http://evil.example"), "another website can't use the login")
check(login(good)[0] == 401, "the same code doesn't work twice")
check(picture(first, "still") > 0, "a still desktop shows a picture right after login"); time.sleep(3)
w1 = stream(first, timeout=2); w2 = stream(first, timeout=2); time.sleep(1); kicked = None
try:
    for _ in range(200):
        op, d = w1.recv_data()
        if op == 8: kicked = struct.unpack(">H", d[:2])[0]; break
except Exception as e: kicked = repr(e)
check(kicked == 1008, f"a second tab takes over from the first ({kicked})"); w2.close(); w1.close(); time.sleep(1)
# --- sound ---
subprocess.run(["adb", "push", "tone.jar", "/data/local/tmp/tone.jar"])
vol = lambda: (re.findall(r"volume is (\d+)", sh("cmd media_session volume --stream 3 --get")) or ["?"])[0]
def play(sec): return subprocess.Popen(["adb", "shell", f"CLASSPATH=/data/local/tmp/tone.jar app_process / Tone {sec}"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
def finished(t, sec):
    try: return t.communicate(timeout=sec)[0].decode().strip()[-200:]
    except subprocess.TimeoutExpired: t.kill(); sh("pkill -f [T]one"); return None
time.sleep(12); print("TONE idle route:", finished(play(3), 25)); before = vol()   # engine capture is off: nobody is watching
ws = stream(first, timeout=1); time.sleep(3); quiet = sound(ws, 2)
tone = play(12); time.sleep(3)
heard = sound(ws, 5); print("SOUND", quiet, heard, "volume", before, vol())
check(heard[0] > 4 and abs(heard[2] - 1000) < 30, f"phone sound arrives in the browser: {heard[0]:.1f} s, {heard[2]:.0f} Hz"); check(heard[1] > 6000, f"at full loudness ({heard[1]:.0f} of 11300)"); check(quiet[0] < 1, "silence is not transmitted")
print("TONE while watched:", finished(tone, 25)); tone = play(25); time.sleep(4); ws.close(); print("TONE viewer leaves midway:", finished(tone, 50))
time.sleep(4); check(vol() == before, f"phone's own volume is unchanged ({before} -> {vol()})")
print("SOUNDLOG", [l for l in open("e.log").read().splitlines() if "sound" in l]); check("back on the phone" in open("e.log").read(), "sound returns to the phone after the viewer leaves")
next_minute()
second = login(codes())[1]; check(bool(second) and refused(cookie=first), "a new login with the next code ends the old one")
check(panel() == "Off", "phone panel goes dark after login"); check(not locked(), "phone is not locked (desktop mode)")
ws = stream(second); alive = True; end = time.time() + 75
while time.time() < end:
    try: ws.recv()
    except websocket.WebSocketTimeoutException: pass
    except Exception as e: alive = False; print(repr(e)); break
check(alive, "an idle viewer stays connected for 75 s")
check(panel() == "Off" and not locked(), "still dark and unlocked past the 15 s screen timeout"); ws.close(); picture(second, "desktop")
# --- a real browser ---
from selenium import webdriver
o = webdriver.ChromeOptions(); [o.add_argument(x) for x in ("--headless=new", "--no-sandbox", "--window-size=1100,700")]
b = webdriver.Chrome(options=o); next_minute()
b.get("http://127.0.0.1:8080/"); b.save_screenshot("login.png")
b.find_element("id", "code").send_keys(codes()); b.find_element("tag name", "button").click(); time.sleep(8)
b.set_window_size(1100, 700)
for size in ((1100, 700), (500, 900), (1600, 500)):
    b.set_window_size(*size); time.sleep(2)
    r = b.execute_script("var r=v.getBoundingClientRect();return {l:r.left,t:r.top,r:r.right,b:r.bottom,W:innerWidth,H:innerHeight,vw:v.videoWidth,vh:v.videoHeight,bar:document.getElementById('bar').offsetHeight,sw:document.documentElement.scrollWidth,sh:document.documentElement.scrollHeight}")
    inside = r["l"] >= 0 and r["t"] >= r["bar"] - 1 and r["r"] <= r["W"] + 1 and r["b"] <= r["H"] + 1 and r["sw"] <= r["W"] and r["sh"] <= r["H"]
    fills = min(r["W"] - (r["r"] - r["l"]), r["H"] - r["bar"] - (r["b"] - r["t"])) < 3
    check(r["vw"] > 0 and inside and fills and abs((r["r"]-r["l"])/(r["b"]-r["t"]) - r["vw"]/r["vh"]) < .02, f"video fits window {size} completely {r}")
    b.save_screenshot(f"web{size[0]}.png")
for n in ("login", "web1100", "web500"):
    subprocess.run(["convert", n + ".png", "-resize", "600x500", "-quality", "70", n + ".jpg"]); print(f"SHOT {n} " + base64.b64encode(open(n + ".jpg", "rb").read()).decode())
b.quit()
stop(p); check(panel() == "On", "panel is back on after stopping")
p = start(); ck = login(codes())[1]; picture(ck, "again"); time.sleep(3); sh("input keyevent 26"); time.sleep(3); check(locked(), "power button still locks the phone")
sh("input keyevent 224"); time.sleep(3); check(panel() == "On", "waking the phone brings its screen back")
unlock(); check(panel() == "On" and not locked(), "phone can be unlocked during a stream")
sh("input keyevent 223"); time.sleep(3); stop(p); check(panel() == "Off", "a sleeping phone stays dark after stopping")
unlock(); check(panel() == "On", "and wakes normally")
# --- single app with the phone properly locked, lying on the desk ---
unlock(); print("LINES", [l for l in open("e.log").read().splitlines() if "power" in l or "lock" in l][-6:])
p = start("--mode=app --pkg=com.android.settings --w=1080 --h=1920 --dpi=320"); next_minute(); ck = login(codes())[1]
picture(ck, "app_first"); time.sleep(6); check(locked(), "single app: phone is really locked"); check(panel() == "Off", "single app: phone is dark")
def alive(tag):
    ws = stream(ck, timeout=1)
    def drain(sec):
        c = 0; end = time.time() + sec
        while time.time() < end:
            try: ws.recv(); c += 1
            except websocket.WebSocketTimeoutException: pass
        return c
    drain(3); n = 0
    for a, b in ((.8, .3), (.3, .8)):
        for m in (f"0,0.5,{a}", f"2,0.5,{b}", f"1,0.5,{b}"): ws.send(m)
        n += drain(3)
    ws.close(); check(n > 5, f"single app: scrolling works {tag} ({n} frames)")
alive("while locked"); time.sleep(45); check(locked() and panel() == "Off", "single app: still locked and dark a minute later"); alive("a minute later"); picture(ck, "app_locked")
sh("input keyevent 26"); time.sleep(5); a = panel(); print("POWER1", a, locked()); alive("after pressing power")
if a == "On":   # shared power state (Android 17): the button toggles the screen
    check(locked(), "power shows the lock screen"); sh("input keyevent 26"); time.sleep(5)
    check(panel() == "Off" and locked(), "power again: dark and locked"); alive("after pressing power twice")
sh("input keyevent 26"); time.sleep(5); unlock(); time.sleep(1); check(not locked() and panel() == "On", "phone can be unlocked and used"); alive("while the phone is in use")
print("LINES", [l for l in open("e.log").read().splitlines() if "power" in l or "lock" in l or "Error" in l][-9:]); # Stop kills the engine while it is capturing: it can't clean up, the speaker volume must survive that.
ws = stream(ck, timeout=1); time.sleep(4); during = vol(); sh("pkill -f 'helper.[M]ain'"); time.sleep(4)
check(vol() == before, f"stopping mid-stream leaves the phone's volume alone ({before}, while streaming {during}, now {vol()})")
print("LINES2", [l for l in open("e.log").read().splitlines() if "disconn" in l or "connection" in l or "logged" in l][-14:]); stop(p); check(panel() == "On", "screen is on after stopping")
print("ELOG", [l for l in open("e.log").read().splitlines() if "panel" in l or "FAIL" in l])
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
