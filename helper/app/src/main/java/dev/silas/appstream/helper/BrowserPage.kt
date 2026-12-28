package dev.silas.appstream.helper

/**
 * Browser client. Uses MSE via jMuxer rather than WebCodecs: MSE works in a plain
 * (non-secure) http context and decodes H.264 reliably in both Firefox and Chrome, so the
 * page works at http://<phone-ip>:<port> with no HTTPS. jMuxer (MIT) is bundled, so no outside
 * script runs in a page that controls the phone, and the viewer needs no internet.
 *
 * Deliberately uses no '$' so it stays a plain Kotlin raw string. In AppStream proper this is
 * replaced by the vm-droid server's UI + OTP.
 */
object BrowserPage {
    /** [message] is always one of our own fixed texts, never user input. */
    fun login(message: String) = LOGIN.replace("%MESSAGE%", message)

    private val LOGIN = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>AppStream login</title>
<style>
  html,body{height:100%;margin:0;background:#111;color:#ddd;font:16px system-ui}
  body{display:grid;place-items:center}
  form{display:grid;gap:14px;width:min(300px,86vw)}
  h1{font-size:22px;margin:0}
  p{margin:0;color:#aaa;line-height:1.4}
  #msg{color:#fb7185}
  #msg:empty{display:none}
  input{font:600 28px ui-monospace,monospace;letter-spacing:.25em;text-align:center;padding:10px;border-radius:10px;border:1px solid #444;background:#1b1b1b;color:#fff}
  button{font:600 16px system-ui;padding:12px;border:0;border-radius:10px;background:#0ea5e9;color:#04121b;cursor:pointer}
  input:focus-visible,button:focus-visible{outline:3px solid #7dd3fc;outline-offset:2px}
</style>
</head>
<body>
<form method="post" action="/login">
  <h1>AppStream</h1>
  <p id="msg" role="alert">%MESSAGE%</p>
  <label for="code"><p>Enter the 6-digit code shown in AppStream on your phone.</p></label>
  <input id="code" name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="7" required autofocus />
  <button>Log in</button>
</form>
</body>
</html>
""".trimIndent()

    val HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>AppStream</title>
<style>
  html,body{margin:0;background:#111;color:#ddd;font:14px system-ui}
  #bar{padding:4px 12px;background:#1b1b1b;white-space:nowrap;overflow:hidden;display:flex;gap:16px;align-items:center}
  body{height:100vh;height:100dvh;display:flex;flex-direction:column;overflow:hidden}
  #stage{flex:1;min-height:0;display:grid;place-items:center;overflow:hidden}
  video{display:block;background:#000;touch-action:none;outline:none}
  b{color:#6cf}
</style>
<script src="/jmuxer.js"></script>
</head>
<body>
<div id="bar">
  <span>AppStream</span>
  <span>fed: <b id="fed">0</b></span>
  <span id="state">connecting...</span>
  <span id="kb" style="color:#888">keyboard: click the video, then type</span>
</div>
<div id="stage"><video id="v" autoplay muted playsinline tabindex="0"></video></div>
<script>
var v = document.getElementById('v');
var elFed = document.getElementById('fed'), elState = document.getElementById('state');
var END = [0, 0, 0, 1, 9, 240];
var fed = 0, jmuxer = null, ws = null;

// Largest size that fits the window completely. Sizing the element itself (rather than letterboxing
// inside it) keeps click positions exact.
var stage = document.getElementById('stage');
function fit(){
  var w = v.videoWidth || 16, h = v.videoHeight || 9;
  var k = Math.min(stage.clientWidth / w, stage.clientHeight / h);
  v.style.width = Math.floor(w * k) + 'px'; v.style.height = Math.floor(h * k) + 'px';
}
new ResizeObserver(fit).observe(stage);
v.addEventListener('loadedmetadata', fit); v.addEventListener('resize', fit); fit();

// jMuxer drops everything that arrives before the browser's media source is open, so connect after.
function initMuxer(){
  jmuxer = new JMuxer({
    node: 'v',
    mode: 'video',
    flushingTime: 0,     // lowest latency
    maxDelay: 200,
    clearBuffer: true,
    fps: 60,
    onReady: function(again){ if (!again) connect(); },
    onError: function(e){ elState.textContent = 'player error: ' + (e.error || e); },
    onMissingVideoFrames: function(){ /* ignore */ }
  });
  // A frame that arrives while the previous one is being appended would wait for the next frame,
  // which on a still screen never comes.
  var lastTime = -1, jumpedTo = -1;
  setInterval(function(){
    if (jmuxer.bufferControllers) jmuxer.releaseBuffer();
    if (!v.buffered.length || v.seeking) return;
    var end = v.buffered.end(v.buffered.length - 1), t = v.currentTime;
    if (v.paused) { var p = v.play(); if (p) p.catch(function(){}); }
    // Browsers may stop a frame or two before the end when nothing follows: show the newest one.
    if (t === lastTime && end - t > 0.006 && jumpedTo !== end) { jumpedTo = end; v.currentTime = end - 0.004; }
    lastTime = t;
  }, 40);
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
  ws.onopen = function(){ elState.textContent = 'connected'; };
  ws.onclose = function(){
    elState.textContent = 'disconnected, retrying...';
    fetch('/session', {cache: 'no-store'})
      .then(function(r){ if (r.status === 401) location.reload(); else setTimeout(connect, 1000); })
      .catch(function(){ setTimeout(connect, 1000); });
  };
  ws.onmessage = function(ev){
    // header: [1 byte type][int64 pts]; payload = Annex-B H.264
    // jMuxer keeps the last unit of a message back until it sees the start of another one. An access
    // unit delimiter (which it ignores) at the end makes it use the frame right away.
    var payload = new Uint8Array(ev.data.byteLength - 9 + END.length);
    payload.set(new Uint8Array(ev.data, 9)); payload.set(END, ev.data.byteLength - 9);
    try {
      // Every message is one complete frame; giving a duration (ms) makes jMuxer show it at once.
      jmuxer.feed({ video: payload, duration: 16 });
      fed++; if (fed < 30 || fed % 30 === 0) elFed.textContent = fed;
      if (fed === 1) elState.textContent = 'streaming';
    } catch (e){ elState.textContent = 'feed error: ' + e.message; }
  };
}
initMuxer();
</script>
</body>
</html>
""".trimIndent()
}
