package dev.silas.appstream.helper

import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Entry point, run via:
 *   CLASSPATH=/data/local/tmp/helper.apk app_process / dev.silas.appstream.helper.Main \
 *       --pkg=com.duolingo --w=1080 --h=1920 --dpi=320 --port=8080
 *
 * Runs the chain logging PASS/FAIL per step so the first on-device run pinpoints any
 * failure. On success it keeps running (Looper.loop) and serves the browser page.
 */
object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        val a = parse(args)
        val pkg = a["pkg"] ?: "com.duolingo"
        val w = (a["w"] ?: "1080").toInt()
        val h = (a["h"] ?: "1920").toInt()
        val dpi = (a["dpi"] ?: "320").toInt()
        val port = (a["port"] ?: "8080").toInt()
        val bitRate = (a["bitrate"] ?: "8000000").toInt()
        val fps = (a["fps"] ?: "30").toInt()
        val path = a["path"] ?: "legacy"            // "legacy" (scrcpy-style) or "vd"
        val screenOff = (a["screenoff"] ?: "1") != "0"
        val mode = a["mode"] ?: "app"               // "app" (one pinned app) or "desktop"
        val desktop = mode == "desktop"

        Log.i("AppStream helper build ${BuildConfig.BUILD_TAG} starting: pkg=$pkg ${w}x$h@$dpi port=$port")

        // A side thread failing must not take the stream down, and must leave a trace.
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Log.e("  UNEXPECTED in ${t.name}: $e"); e.stackTrace.take(8).forEach { Log.e("    at $it") }
            if (t === Looper.getMainLooper()?.thread) kotlin.system.exitProcess(1)
        }
        SystemContext.ensureMainLooper()
        val ctx = step("1 system context") { SystemContext.get() } ?: return
        val stack = VirtualStack(ctx)

        val encoder = step("2 create H.264 encoder") { Encoder(w, h, bitRate, fps) } ?: return
        if (step("3 create virtual display") { stack.createDisplay(encoder.inputSurface, w, h, dpi, path, desktop) } == null) return
        Log.i("  display id ${stack.displayId}")

        // The app shares the secret so it can show the codes; run by hand, the codes go to the log.
        val given = System.getenv("APPSTREAM_SECRET")?.takeIf { it.length >= 32 }
        val secret = given ?: LoginCode.random(16)
        if (given == null) Thread {
            while (true) {
                val now = System.currentTimeMillis()
                Log.i("  login code: ${LoginCode.at(secret, LoginCode.counter(now))}")
                Thread.sleep(LoginCode.PERIOD_MS - now % LoginCode.PERIOD_MS + 50)
            }
        }.apply { isDaemon = true }.start()
        val viewer = CountDownLatch(1)

        val ws = WsServer(
            port = port,
            gate = LoginGate(secret),
            onInput = { action, xn, yn -> stack.onPointer(action, xn * w, yn * h) },
            onKey = { isText, value -> if (isText) stack.typeText(value) else stack.sendKey(value) },
            onClientConnect = { Log.i("  browser connected, forcing keyframe"); encoder.requestKeyFrame(); viewer.countDown() },
        )
        step("4 start encoder") { encoder.start { key, pts, bytes -> ws.broadcastFrame(key, pts, bytes) } } ?: return
        step("5 start web server") { ws.startSafely() } ?: return
        // Desktop: Android itself puts its secondary-display launcher on a decorated display. Never
        // start the phone's own launcher there: it also runs Recents and gestures, and a second
        // instance breaks app switching on the phone until a reboot.
        if (desktop) Log.i("STEP 6 desktop: home is provided by the system")
        else if (step("6 launch $pkg on display") { stack.launch(pkg) } == null) return

        // Hold a wake lock so the device doesn't doze — a virtual display stops rendering
        // while the device is dozing (Android 17 behavior), which turns the stream black.
        val wl = try {
            val pm = ctx.getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "appstream:stream").also { it.acquire() }
        } catch (t: Throwable) { Log.e("  wake lock failed: ${t.message}"); null }
        Log.i(if (wl != null) "  wake lock held (prevents doze)" else "  running without wake lock")

        // Turn the phone's own screen off (like `scrcpy --turn-screen-off`). With the physical
        // display powered off rather than left to doze/lock, the own-group virtual display keeps
        // rendering and the app stays resumed — so the stream survives with the phone unattended.
        if (screenOff) {
            // The desktop launcher and taskbar disappear while the phone is locked; single apps don't care.
            val keepUnlocked = (a["screenoff"] ?: if (desktop) "panel" else "sleep") == "panel"
            if (keepUnlocked) stack.keepPhoneAwake()
            // The login code is on the phone's screen: keep it on until someone has logged in.
            Thread {
                viewer.await(2, TimeUnit.MINUTES)
                if (keepUnlocked && stack.darkenPhoneScreen())
                    PowerControl.restorePanelOnWake(ctx.getSystemService(PowerManager::class.java))
                else stack.lockPhone()
            }.apply { isDaemon = true }.start()
        }

        Log.i("ALL STEPS PASSED. Open one of these in a browser on the same network:")
        for (ip in Lan.hosts()) Log.i("    http://$ip:$port/")
        Log.i("(Ctrl-C to stop.)")

        // Sound goes to the browser while someone watches, and back to the phone 10 s after they left.
        if (a["audio"] != "0") Thread {
            val audio = AudioStreamer(ctx) { ws.broadcastAudio(it) }
            var alone = 0; var failures = 0
            while (failures < 3) {
                Thread.sleep(500)
                alone = if (ws.viewers() > 0) 0 else alone + 1
                try {
                    if (alone == 0 && !audio.running) { audio.start(); Log.i("  sound: to the browser, phone silent") }
                    else if (alone >= 20 && audio.running) { audio.stop(); Log.i("  sound: back on the phone") }
                } catch (t: Throwable) { failures++; Log.e("  sound capture failed: $t"); Thread.sleep(2000) }
            }
        }.apply { name = "audio-control"; isDaemon = true }.start()

        // Watchdog: report encoder output every 2s. When the screen darkens, this shows
        // whether frames stopped (display powered off / dozed) or keep flowing (app left the
        // display, so we're encoding a blank screen). It also re-pins the app if it left.
        Thread {
            var last = 0
            var blankStreak = 0
            while (true) {
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
                val now = encoder.frames()
                val delta = now - last
                last = now
                val topOnDisplay = stack.topActivityOnDisplay()
                Log.i("  [watchdog] frames/2s=$delta  top-on-display=$topOnDisplay")
                // If frames still flow but the target app is no longer on our display, re-pin it.
                // Desktop mode has no single target, so never re-pin there.
                if (!desktop && delta > 0 && topOnDisplay != null && !topOnDisplay.contains(pkg)) {
                    blankStreak++
                    if (blankStreak >= 2) {
                        Log.i("  [watchdog] $pkg left the display — relaunching")
                        try { stack.launch(pkg) } catch (t: Throwable) { Log.e("  relaunch failed: ${t.message}") }
                        blankStreak = 0
                    }
                } else blankStreak = 0
            }
        }.apply { isDaemon = true }.start()

        Looper.loop()
    }

    private fun <T> step(name: String, body: () -> T): T? {
        return try {
            val r = body(); Log.i("STEP $name: PASS"); r
        } catch (t: Throwable) {
            Log.e("STEP $name: FAIL: ${t.message}")
            t.stackTrace.take(6).forEach { Log.e("    at $it") }
            null
        }
    }

    private fun parse(args: Array<String>): Map<String, String> {
        val m = HashMap<String, String>()
        for (arg in args) if (arg.startsWith("--") && arg.contains('=')) {
            m[arg.substring(2, arg.indexOf('='))] = arg.substring(arg.indexOf('=') + 1)
        }
        return m
    }
}
