package dev.silas.appstream.helper

/**
 * Browser client. Uses MSE via jMuxer rather than WebCodecs: MSE works in a plain
 * (non-secure) http context and decodes H.264 reliably in both Firefox and Chrome, so the
 * page works at http://<phone-ip>:<port> with no HTTPS or adb-forward. jMuxer is loaded from
 * a CDN (the viewing browser needs internet; can be inlined later for offline use).
 *
 * Deliberately uses no '$' so it stays a plain Kotlin raw string. In AppStream proper this is
 * replaced by the vm-droid server's UI + OTP.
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
  video{display:block;max-width:100vw;height:auto;background:#000;margin:0 auto;touch-action:none}
  b{color:#6cf}
</style>
<script src="https://cdn.jsdelivr.net/npm/jmuxer@2.0.5/dist/jmuxer.min.js"></script>
</head>
<body>
<div id="bar">
  <span>AppStream</span>
  <span>fed: <b id="fed">0</b></span>
  <span id="state">connecting...</span>
  <span id="kb" style="color:#888">keyboard: click the video, then type</span>
</div>
<video id="v" autoplay muted playsinline tabindex="0"></video>
<script>
var v = document.getElementById('v');
var elFed = document.getElementById('fed'), elState = document.getElementById('state');
var fed = 0, jmuxer = null, ws = null;

function initMuxer(){
  jmuxer = new JMuxer({
    node: 'v',
    mode: 'video',
    flushingTime: 0,     // lowest latency
    clearBuffer: true,
    fps: 30,
    onError: function(e){ elState.textContent = 'muxer error: ' + e; },
    onMissingVideoFrames: function(){ /* ignore */ }
  });
}

function send(action, ev){
  if (!ws || ws.readyState !== 1) return;
  var r = v.getBoundingClientRect();
  if (r.width === 0 || r.height === 0) return;
  var xn = (ev.clientX - r.left) / r.width;
  var yn = (ev.clientY - r.top) / r.height;
  if (xn < 0) xn = 0; if (xn > 1) xn = 1; if (yn < 0) yn = 0; if (yn > 1) yn = 1;
  ws.send(action + ',' + xn.toFixed(4) + ',' + yn.toFixed(4));
}
var down = false;
v.addEventListener('pointerdown', function(e){ down = true; try{ v.setPointerCapture(e.pointerId); }catch(x){} try{ v.focus(); }catch(x){} send(0, e); e.preventDefault(); });
v.addEventListener('pointermove', function(e){ if (down) send(2, e); e.preventDefault(); });
v.addEventListener('pointerup', function(e){ down = false; send(1, e); e.preventDefault(); });
v.addEventListener('pointercancel', function(e){ down = false; send(1, e); });

// Keyboard: printable chars go as text; named keys map to Android keycodes.
var elKb = document.getElementById('kb');
v.addEventListener('focus', function(){ elKb.textContent = 'keyboard: ON'; elKb.style.color = '#6cf'; });
v.addEventListener('blur',  function(){ elKb.textContent = 'keyboard: click the video, then type'; elKb.style.color = '#888'; });
var KEYMAP = {Backspace:67, Enter:66, Tab:61, Escape:111, Delete:112,
  ArrowUp:19, ArrowDown:20, ArrowLeft:21, ArrowRight:22, Home:3, End:123, PageUp:92, PageDown:93};
v.addEventListener('keydown', function(e){
  if (!ws || ws.readyState !== 1) return;
  var k = e.key;
  if (k === ' ') { ws.send('k,62'); e.preventDefault(); return; }        // SPACE
  if (k.length === 1) { ws.send('t,' + k); e.preventDefault(); return; } // printable
  if (KEYMAP[k] !== undefined) { ws.send('k,' + KEYMAP[k]); e.preventDefault(); }
});

function connect(){
  ws = new WebSocket('ws://' + location.host + '/stream');
  ws.binaryType = 'arraybuffer';
  ws.onopen = function(){ elState.textContent = 'connected'; if (!jmuxer) initMuxer(); };
  ws.onclose = function(){ elState.textContent = 'disconnected, retrying...'; setTimeout(connect, 1000); };
  ws.onmessage = function(ev){
    // header: [1 byte type][int64 pts]; payload = Annex-B H.264
    var payload = new Uint8Array(ev.data, 9);
    try {
      jmuxer.feed({ video: payload });
      fed++; if (fed % 30 === 0) elFed.textContent = fed;
      if (fed === 1) elState.textContent = 'streaming';
    } catch (e){ elState.textContent = 'feed error: ' + e.message; }
  };
}
connect();
</script>
</body>
</html>
""".trimIndent()
}
