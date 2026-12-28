"""Shared by the checks: log in like a browser does and look at the stream."""
import base64, glob, hashlib, hmac, http.client, struct, subprocess, time, websocket
SECRET = "0123456789abcdef" * 2
def now():   # the phone's clock, not this machine's
    return int(subprocess.run(["adb", "shell", "date", "+%s%3N"], capture_output=True, text=True).stdout) / 1000
def next_minute(): time.sleep(61 - now() % 60)
def codes(secret=SECRET):
    c = int(now()) // 60
    f = lambda n: "%06d" % (struct.unpack(">Q", hmac.new(secret.encode(), struct.pack(">q", n), hashlib.sha256).digest()[:8])[0] % 1000000)
    return f(c)
def http_(method, path, body=None, cookie=None):
    h = http.client.HTTPConnection("127.0.0.1", 8080, timeout=10); hd = {}
    if body is not None: hd["Content-Type"] = "application/x-www-form-urlencoded"
    if cookie: hd["Cookie"] = cookie
    h.request(method, path, body, hd); r = h.getresponse(); t = r.read().decode(errors="replace")
    return r.status, (r.getheader("Set-Cookie") or "").split(";")[0], t
def login(code):
    return http_("POST", "/login", "code=" + code)
def stream(cookie, timeout=2, origin="http://127.0.0.1:8080"):
    return websocket.create_connection("ws://127.0.0.1:8080/stream", timeout=timeout, cookie=cookie, origin=origin)
def picture(cookie, name, poke=False):
    data = b""; ws = stream(cookie); end = time.time() + 5
    while time.time() < end:
        try: m = ws.recv(); data += m[9:] if m[0] < 3 else b""
        except websocket.WebSocketTimeoutException: pass
        except websocket.WebSocketConnectionClosedException:
            print("DROPPED", name, "after", round(5 - (end - time.time()), 1), "s,", len(data), "bytes"); time.sleep(1); data = b""; ws = stream(cookie)
    ws.close(); open("f.h264", "wb").write(data)
    subprocess.run("rm -f f_*.jpg; ffmpeg -v error -y -i f.h264 -vf scale=640:-1 -q:v 7 f_%04d.jpg", shell=True)
    fs = sorted(glob.glob("f_*.jpg")); print("FRAMES", name, len(fs))
    if fs: print(f"SHOT {name} " + base64.b64encode(open(fs[-1], "rb").read()).decode())
    return len(fs)
def sound(ws, sec):
    """PCM received within sec seconds: (seconds of audio, loudness, pitch in Hz)."""
    pcm = b""; end = time.time() + sec
    while time.time() < end:
        try: m = ws.recv(); pcm += m[9:] if m[0] == 3 else b""
        except websocket.WebSocketTimeoutException: pass
    left = struct.unpack("<%dh" % (len(pcm) // 2), pcm)[::2]; mid = left[len(left)//4: len(left)*3//4]
    if len(mid) < 1000: return len(left) / 48000, 0, 0
    rms = (sum(x * x for x in mid) / len(mid)) ** .5; ups = sum(1 for a, b in zip(mid, mid[1:]) if a < 0 <= b)
    return len(left) / 48000, rms, ups * 48000 / len(mid)
