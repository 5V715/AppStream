"""Plays a recorded H.264 stream through the real page in real Chrome. No emulator needed."""
import re, subprocess, asyncio, threading, time, base64, struct, sys
from websockets.asyncio.server import serve
from websockets.http11 import Response
from websockets.datastructures import Headers
from selenium import webdriver
kt = open("helper/app/src/main/java/dev/silas/appstream/helper/BrowserPage.kt").read()
html = re.search(r'val HTML = """\n(.*?)\n"""', kt, re.S)[1]; login = re.search(r'val LOGIN = """\n(.*?)\n"""', kt, re.S)[1]
csp = "".join(re.findall(r'"([^"]*)"', re.search(r'"Content-Security-Policy",(.*?)\)\n', open("helper/app/src/main/java/dev/silas/appstream/helper/WsServer.kt").read(), re.S)[1]))
js = open("helper/app/src/main/resources/web/jmuxer.min.js").read()
size, nframes = sys.argv[1], int(sys.argv[2])
L = nframes - 1   # all frames mid grey, the last but one bright, the last dark: easy to tell apart
subprocess.run(f"ffmpeg -v error -y -f lavfi -i \"nullsrc=size={size}:rate=30,format=yuv420p,geq=lum='if(eq(N,{L}),40,if(eq(N,{L-1}),200,120))':cb=128:cr=128\" -frames:v {nframes} -pix_fmt yuv420p -c:v libx264 -bf 0 -profile:v baseline -g 300 -x264opts slices=1 -bsf:v h264_metadata=aud=remove -f h264 t.h264", shell=True, check=True)
raw = open("t.h264", "rb").read(); parts = [p for p in re.split(b"\x00\x00\x00\x01|\x00\x00\x01", raw) if p]
frames, head = [], b""
for p in parts:
    head += b"\x00\x00\x00\x01" + p
    if p[0] & 31 in (1, 5): frames.append((p[0] & 31 == 5, head)); head = b""
print("frames", len(frames), "csp", csp)
opened = []; conn = []; got = []; more = asyncio.Event(); loop = None
def req(conn, r):
    b = {"/": (html, "text/html; charset=utf-8"), "/login": (login.replace("%MESSAGE%", "Too many wrong codes. Try again in 30 seconds."), "text/html; charset=utf-8"), "/jmuxer.js": (js, "text/javascript"), "/session": ("ok", "text/plain")}.get(r.path)
    if b: return Response(200, "OK", Headers({"Content-Type": b[1], "Content-Security-Policy": csp, "Content-Length": str(len(b[0].encode()))}), b[0].encode())
async def ws(c):
    conn[:] = [c]; opened.append(c)
    async def push(fs):
        for i, (k, f) in fs: await c.send(bytes([1 if k else 2]) + struct.pack(">q", i * 33333) + f)
    todo = list(enumerate(frames)); await push(todo[:-1] or todo)          # then a still screen
    async def later(): await more.wait(); await push(todo[-1:])
    asyncio.create_task(later())
    async for m in c: got.append(m)
async def main():
    global loop; loop = asyncio.get_running_loop()
    async with serve(ws, "127.0.0.1", 8099, process_request=req): await asyncio.Future()
threading.Thread(target=lambda: asyncio.run(main()), daemon=True).start(); time.sleep(1)
if len(sys.argv) > 3 and sys.argv[3] == "firefox":
    o = webdriver.FirefoxOptions(); o.add_argument("-headless"); b = webdriver.Firefox(options=o); b.get_log = lambda _: []
else:
    o = webdriver.ChromeOptions(); [o.add_argument(x) for x in ("--headless=new", "--no-sandbox")]; o.set_capability("goog:loggingPrefs", {"browser": "ALL"})
    b = webdriver.Chrome(options=o)
fails = []
def check(ok, m): print(("PASS " if ok else "FAIL ") + m); ok or fails.append(m)
def shot(n):
    b.save_screenshot(n + ".png"); subprocess.run(["convert", n + ".png", "-resize", "600x500", "-quality", "70", n + ".jpg"]); print(f"SHOT {n} " + base64.b64encode(open(n + ".jpg", "rb").read()).decode())
b.set_window_size(1100, 700); b.get("http://127.0.0.1:8099/login"); shot("login")
b.get("http://127.0.0.1:8099/"); time.sleep(5)
print("STATE", b.execute_script("return {state:elState.textContent,fed:fed,rs:v.readyState,err:v.error&&v.error.message,ct:v.currentTime,vw:v.videoWidth,buf:v.buffered.length?[v.buffered.start(0),v.buffered.end(0)]:null,paused:v.paused}"))
for l in b.get_log("browser"): print("CONSOLE", l["message"][:300])
# The newest frame sent must be the one on screen, before and after a pause.
import io; from PIL import Image, ImageStat
def grey():
    js = "var c=document.createElement('canvas');c.width=16;c.height=9;c.getContext('2d').drawImage(v,0,0,16,9);return c.toDataURL()"
    return ImageStat.Stat(Image.open(io.BytesIO(base64.b64decode(b.execute_script(js).split(",")[1]))).convert("L")).mean[0]
g = grey()
if nframes == 1: check(g < 70, f"the only frame is visible ({g:.0f})")
else:
    check(g > 180, f"newest frame is visible on a still screen ({g:.0f})")
    loop.call_soon_threadsafe(more.set); time.sleep(.5); g = grey(); check(g < 70, f"a single later change appears within half a second ({g:.0f})")
# --- sound: a 1 kHz tone, left ear only ---
print("SOUND0", b.execute_script("return [audio && audio.state, elSound.textContent]"))
import math
def tone(k): return b"\x03" + bytes(8) + b"".join(struct.pack("<hh", int(16000 * math.sin(2 * math.pi * 1000 * (k * 960 + i) / 48000)), 0) for i in range(960))
b.find_element("id", "sound").click() if b.find_element("id", "sound").text != "Sound: on" else None
t0 = time.time()
while time.time() - t0 < 8 and b.find_element("id", "sound").text != "Sound: on": time.sleep(.1)
print(f"SOUND started after {time.time() - t0:.1f} s"); print("SOUND1", b.execute_script("return [audio && audio.state, elSound.textContent]")); check(b.find_element("id", "sound").text == "Sound: on", "sound turns on with a click")
b.execute_script("""window.peaks=[];window.lg=[];var op=playSound,got=0,sch=0,oc=audio.createBufferSource.bind(audio);audio.createBufferSource=function(){sch++;return oc()};playSound=function(d){got++;op(d)};setInterval(function(){lg.push([got,sch,+audio.currentTime.toFixed(2),+playAt.toFixed(2),audio.state])},300);var sp=audio.createChannelSplitter(2);speaker().connect(sp);window.an=[0,1].map(function(c){var a=audio.createAnalyser();a.fftSize=2048;sp.connect(a,c);return a});
setInterval(function(){peaks.push(an.map(function(a){var f=new Float32Array(1024),t=new Float32Array(2048);a.getFloatFrequencyData(f);a.getFloatTimeDomainData(t);var m=0;for(var i=1;i<1024;i++)if(f[i]>f[m])m=i;var q=0;t.forEach(function(x){q+=x*x});return [m*48000/2048,Math.sqrt(q/2048)]}))},50)""")
async def play():
    # The phone captures against a real clock: exactly one packet per 20 ms on average, with some jitter.
    import random; t0 = time.monotonic()
    for k in range(300):
        await asyncio.sleep(max(0, t0 + k * .02 + random.random() * .03 - time.monotonic())); await conn[0].send(tone(k))
asyncio.run_coroutine_threadsafe(play(), loop).result(); pk = b.execute_script("return peaks")
first = next((i for i, x in enumerate(pk) if x[0][1] > .3), 0); last = max([i for i, x in enumerate(pk) if x[0][1] > .3] or [0])
gaps = sum(1 for x in pk[first:last + 1] if x[0][1] < .3); loud = [x for x in pk[first:last + 1] if x[0][1] >= .3]; print("CLOCK [received, played, audio clock, next start, state]", b.execute_script("return lg")); print("GAPS", gaps, "of", last + 1 - first); print("AUDIO", len(pk), len(loud), pk[len(pk)//2])
check(len(loud) >= 35 and gaps == 0 and all(abs(x[0][0] - 1000) < 40 for x in loud), "tone plays at the right pitch without gaps"); lag = [x[3] - x[2] for x in b.execute_script("return lg")[-6:]]; check(max(lag) < .2, f"sound stays close to live (at most {max(lag) * 1000:.0f} ms queued)"); check(all(x[1][1] < .01 for x in pk), "left and right stay separate")
b.find_element("id", "sound").click(); time.sleep(.3); check(b.find_element("id", "sound").text == "Sound: off", "sound can be turned off")
check(len(opened) == 1, f"the page opens exactly one connection ({len(opened)})")
W, H = map(int, size.split("x"))
for s in ((1100, 700), (500, 900), (1600, 500)):
    b.set_window_size(*s); time.sleep(1)
    r = b.execute_script("var r=v.getBoundingClientRect(),d=document.documentElement;return {l:r.left,t:r.top,r:r.right,b:r.bottom,W:innerWidth,H:innerHeight,vw:v.videoWidth,vh:v.videoHeight,bar:document.getElementById('bar').offsetHeight,sw:d.scrollWidth,sh:d.scrollHeight}")
    w, h = r["r"] - r["l"], r["b"] - r["t"]
    check(r["vw"] == W and r["vh"] == H, f"{s}: picture is showing")
    check(r["l"] >= 0 and r["t"] >= r["bar"] - 1 and r["r"] <= r["W"] + 1 and r["b"] <= r["H"] + 1 and r["sw"] <= r["W"] and r["sh"] <= r["H"], f"{s}: fits completely, no scrolling")
    check(min(r["W"] - w, r["H"] - r["bar"] - h) < 3 and abs(w / h - W / H) < .02, f"{s}: as large as possible, undistorted")
    shot(f"web{s[0]}")
from selenium.webdriver import ActionChains
got.clear(); ActionChains(b).move_to_element(b.find_element("id", "v")).click().send_keys("aß,").perform(); time.sleep(1); print("SENT", got)
check(any(re.match(r"0,0\.(49|50)\d*,0\.(49|50)", m) for m in got), "clicking the middle lands in the middle"); check("t,a" in got and "t,ß" in got and "t,," in got, "typing is sent")
b.quit()   # a leftover browser would keep reconnecting and disturb the next run
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
