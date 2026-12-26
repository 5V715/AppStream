package dev.silas.appstream.helper

/**
 * The browser client, embedded as a string (the helper has no AssetManager under
 * app_process). WebCodecs H.264 decode to a canvas, and pointer events sent back as
 * normalized touch coordinates. Deliberately uses no '$' so it stays a plain Kotlin
 * raw string. In AppStream proper this is replaced by the vm-droid server's UI + OTP.
 */
object BrowserPage {
    val HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>AppStream</title>
<style>
  html,body{margin:0;background:#111;color:#ddd;font:14px system-ui}
  #bar{padding:8px 12px;background:#1b1b1b;display:flex;gap:16px;align-items:center}
  canvas{display:block;max-width:100vw;height:auto;background:#000;margin:0 auto;touch-action:none}
  b{color:#6cf}
</style>
</head>
<body>
<div id="bar">
  <span>AppStream</span>
  <span>latency: <b id="lat">-</b> ms</span>
  <span>fps: <b id="fps">-</b></span>
  <span id="state">connecting...</span>
</div>
<canvas id="c"></canvas>
<script>
var cv = document.getElementById('c');
var ctx = cv.getContext('2d');
var elLat = document.getElementById('lat'), elFps = document.getElementById('fps'), elState = document.getElementById('state');
var decoder = null, configured = false, frames = 0, lastFpsT = performance.now();
var recvT = [];
var ws = null;

function hex2(n){ var s = n.toString(16); return s.length < 2 ? '0' + s : s; }

function codecFromAnnexB(u8){
  for (var i = 0; i + 6 < u8.length; i++){
    if (u8[i] === 0 && u8[i+1] === 0 && u8[i+2] === 1){
      if ((u8[i+3] & 0x1f) === 7){ return 'avc1.' + hex2(u8[i+4]) + hex2(u8[i+5]) + hex2(u8[i+6]); }
    }
  }
  return 'avc1.42e01e';
}

function draw(frame){
  if (cv.width !== frame.displayWidth || cv.height !== frame.displayHeight){
    cv.width = frame.displayWidth; cv.height = frame.displayHeight;
  }
  ctx.drawImage(frame, 0, 0);
  frame.close();
  frames++;
  var now = performance.now();
  var t0 = recvT.shift();
  if (t0 != null) elLat.textContent = Math.round(now - t0);
  if (now - lastFpsT >= 1000){ elFps.textContent = frames; frames = 0; lastFpsT = now; }
}

function ensureDecoder(firstKeyBytes){
  if (configured) return;
  decoder = new VideoDecoder({ output: draw, error: function(e){ elState.textContent = 'decoder error: ' + e.message; } });
  decoder.configure({ codec: codecFromAnnexB(firstKeyBytes), optimizeForLatency: true, hardwareAcceleration: 'prefer-hardware' });
  configured = true;
}

function send(action, ev){
  if (!ws || ws.readyState !== 1) return;
  var r = cv.getBoundingClientRect();
  var xn = (ev.clientX - r.left) / r.width;
  var yn = (ev.clientY - r.top) / r.height;
  if (xn < 0) xn = 0; if (xn > 1) xn = 1; if (yn < 0) yn = 0; if (yn > 1) yn = 1;
  ws.send(action + ',' + xn.toFixed(4) + ',' + yn.toFixed(4));
}
var down = false;
cv.addEventListener('pointerdown', function(e){ down = true; cv.setPointerCapture(e.pointerId); send(0, e); e.preventDefault(); });
cv.addEventListener('pointermove', function(e){ if (down) send(2, e); e.preventDefault(); });
cv.addEventListener('pointerup', function(e){ down = false; send(1, e); e.preventDefault(); });
cv.addEventListener('pointercancel', function(e){ down = false; send(1, e); });

function connect(){
  ws = new WebSocket('ws://' + location.host + '/stream');
  ws.binaryType = 'arraybuffer';
  ws.onopen = function(){ elState.textContent = 'connected'; };
  ws.onclose = function(){ elState.textContent = 'disconnected, retrying...'; configured = false; decoder = null; setTimeout(connect, 1000); };
  ws.onmessage = function(ev){
    var dv = new DataView(ev.data);
    var type = dv.getUint8(0);
    var ptsUs = Number(dv.getBigInt64(1));
    var payload = new Uint8Array(ev.data, 9);
    var isKey = type === 1;
    if (isKey) ensureDecoder(payload);
    if (!configured) return;
    try {
      recvT.push(performance.now());
      decoder.decode(new EncodedVideoChunk({ type: isKey ? 'key' : 'delta', timestamp: ptsUs, data: payload }));
    } catch (e){ recvT.pop(); elState.textContent = 'decode throw: ' + e.message; }
  };
}
connect();
</script>
</body>
</html>
""".trimIndent()
}
