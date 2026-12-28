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
subprocess.run(f"ffmpeg -v error -y -f lavfi -i testsrc=size={size}:rate=30 -frames:v {nframes} -c:v libx264 -profile:v baseline -g 300 -x264opts slices=1 -bsf:v h264_metadata=aud=remove -f h264 t.h264", shell=True, check=True)
raw = open("t.h264", "rb").read(); parts = [p for p in re.split(b"\x00\x00\x00\x01|\x00\x00\x01", raw) if p]
frames, head = [], b""
for p in parts:
    head += b"\x00\x00\x00\x01" + p
    if p[0] & 31 in (1, 5): frames.append((p[0] & 31 == 5, head)); head = b""
print("frames", len(frames), "csp", csp)
got = []
def req(conn, r):
    b = {"/": (html, "text/html; charset=utf-8"), "/login": (login.replace("%MESSAGE%", "Too many wrong codes. Try again in 30 seconds."), "text/html; charset=utf-8"), "/jmuxer.js": (js, "text/javascript"), "/session": ("ok", "text/plain")}.get(r.path)
    if b: return Response(200, "OK", Headers({"Content-Type": b[1], "Content-Security-Policy": csp, "Content-Length": str(len(b[0].encode()))}), b[0].encode())
async def ws(c):
    for i, (k, f) in enumerate(frames): await c.send(bytes([1 if k else 2]) + struct.pack(">q", i * 33333) + f)   # then a still screen: nothing more
    async for m in c: got.append(m)
async def main():
    async with serve(ws, "127.0.0.1", 8099, process_request=req): await asyncio.Future()
threading.Thread(target=lambda: asyncio.run(main()), daemon=True).start(); time.sleep(1)
o = webdriver.ChromeOptions(); [o.add_argument(x) for x in ("--headless=new", "--no-sandbox")]; o.set_capability("goog:loggingPrefs", {"browser": "ALL"})
b = webdriver.Chrome(options=o); fails = []
def check(ok, m): print(("PASS " if ok else "FAIL ") + m); ok or fails.append(m)
def shot(n):
    b.save_screenshot(n + ".png"); subprocess.run(["convert", n + ".png", "-resize", "600x500", "-quality", "70", n + ".jpg"]); print(f"SHOT {n} " + base64.b64encode(open(n + ".jpg", "rb").read()).decode())
b.set_window_size(1100, 700); b.get("http://127.0.0.1:8099/login"); shot("login")
b.get("http://127.0.0.1:8099/"); time.sleep(5)
print("STATE", b.execute_script("return {state:elState.textContent,fed:fed,rs:v.readyState,err:v.error&&v.error.message,ct:v.currentTime,vw:v.videoWidth,buf:v.buffered.length?[v.buffered.start(0),v.buffered.end(0)]:null,paused:v.paused}"))
for l in b.get_log("browser"): print("CONSOLE", l["message"][:300])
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
print("RESULT", "FAILED" if fails else "OK"); sys.exit(bool(fails))
