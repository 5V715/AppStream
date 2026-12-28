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
def start():
    p = subprocess.Popen(["adb", "shell", f"APPSTREAM_SECRET={SECRET} CLASSPATH={apk} app_process / dev.silas.appstream.helper.Main --mode=desktop --w=1280 --h=720 --dpi=160"], stdout=open("e.log", "w"), stderr=subprocess.STDOUT); time.sleep(9); return p
def stop(p):
    sh("pkill -f 'helper.[M]ain'"); time.sleep(2); p.kill(); print(sh(f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.PanelOn")); time.sleep(2)
unlock(); check(not locked(), "phone starts unlocked"); p = start()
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
time.sleep(61 - time.time() % 60)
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
b = webdriver.Chrome(options=o); time.sleep(61 - time.time() % 60)
b.get("http://127.0.0.1:8080/"); b.save_screenshot("login.png")
b.find_element("id", "code").send_keys(codes()); b.find_element("tag name", "button").click(); time.sleep(8)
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
# --- experiment: can the desktop live with a really locked phone? ---
if True:
    unlock(); open("e.log", "w").close(); p = start(); ck = login(codes())[1]
    if not ck: time.sleep(61 - time.time() % 60); ck = login(codes())[1]
    picture(ck, "x_unlocked"); d = re.search(r"display id (\d+)", open("e.log").read())[1]
    def note(t):
        dd = sh("dumpsys display"); print("EXP", t, "locked", locked(), "wake", re.findall(r"mWakefulness=(\w+)", sh("dumpsys power"))[:1], "power", re.findall(r"powerMode=(\w+)", sh("dumpsys SurfaceFlinger")), "states", re.findall(r"mScreenState=(\w+)", dd))
        try: picture(ck, "x_" + t)
        except Exception as e: print("EXP", t, repr(e))
    print("EXP groups", re.findall(r"(?:PowerGroup|powerGroup|mGroupId|groupId).{0,90}", sh("dumpsys power"))[:12])
    sh("input keyevent 223"); time.sleep(4); note("sleep")
    sh(f"input -d {d} keyevent 224"); time.sleep(4); note("sleep_wakeD")
    sh(f"am start -W --display {d} -n com.android.settings/.Settings"); time.sleep(4); note("sleep_app")
    sh(f"input -d {d} keyevent 3"); time.sleep(3); note("sleep_home")
    unlock(); print("EXP cmds", sh("cmd power help | head -30")[:1500])
    sh(f"cmd power sleep 0" ); sh("input -d 0 keyevent 223"); time.sleep(4); note("sleep_d0")
    stop(p)
print("ELOG", [l for l in open("e.log").read().splitlines() if "panel" in l or "FAIL" in l])
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
