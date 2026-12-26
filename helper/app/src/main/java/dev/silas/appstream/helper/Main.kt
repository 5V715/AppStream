package dev.silas.appstream.helper

import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Entry point, run via:
 *   CLASSPATH=/data/local/tmp/helper.apk app_process / dev.silas.appstream.helper.Main \
 *       --pkg=com.duolingo --w=1080 --h=1920 --dpi=320 --port=8080
 *
 * Runs the full chain, logging PASS/FAIL per step so the first on-device run pinpoints any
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
        val assocArg = a["assoc"]?.toIntOrNull() ?: -1

        Log.i("AppStream helper starting: pkg=$pkg ${w}x$h@$dpi port=$port")

        SystemContext.ensureMainLooper()
        val ctx = step("1 system context") { SystemContext.get() } ?: return
        val stack = VirtualStack(ctx)

        val assoc = if (assocArg >= 0) assocArg else
            step("2 find app-streaming association") {
                val id = stack.findAssociation()
                if (id < 0) error("none found. Create one first:\n" +
                    "  adb shell cmd companiondevice associate 0 com.android.shell 02:00:00:00:00:01 $APP_STREAMING_PROFILE")
                id
            } ?: return
        Log.i("  using association id $assoc")

        val encoder = step("3 create H.264 encoder") { Encoder(w, h, bitRate, fps) } ?: return
        if (step("4 create virtual device") { stack.createDevice(assoc) } == null) return
        if (step("5 create virtual display") { stack.createDisplay(encoder.inputSurface, w, h, dpi) } == null) return
        Log.i("  display id ${stack.displayId}")
        if (step("6 create virtual touchscreen") { stack.createTouchscreen() } == null) return

        val ws = WsServer(
            port = port,
            onInput = { action, xn, yn -> stack.injectTouch(action, xn * w, yn * h) },
            onFirstClient = { encoder.requestKeyFrame() },
        )
        step("7 start encoder") { encoder.start { key, pts, bytes -> ws.broadcastFrame(key, pts, bytes) } } ?: return
        step("8 start web server") { ws.startSafely() } ?: return
        if (step("9 launch $pkg on display") { stack.launch(pkg) } == null) return

        stack.addListeners(
            onTop = { comp -> Log.i("  top activity: ${comp?.flattenToShortString()}") },
            onEmpty = { Log.i("  display empty (app closed)") },
        )

        Log.i("ALL STEPS PASSED. Open one of these in a browser on the same network:")
        for (ip in lanIps()) Log.i("    http://$ip:$port/")
        Log.i("(Ctrl-C to stop.)")

        Looper.loop()
    }

    /** Runs a step, logs PASS/FAIL. Returns the value, or null on failure (caller returns). */
    private fun <T> step(name: String, body: () -> T): T? {
        return try {
            val r = body()
            Log.i("STEP $name: PASS")
            r
        } catch (t: Throwable) {
            Log.e("STEP $name: FAIL: ${t.message}")
            t.stackTrace.take(6).forEach { Log.e("    at $it") }
            null
        }
    }

    private fun parse(args: Array<String>): Map<String, String> {
        val m = HashMap<String, String>()
        for (arg in args) if (arg.startsWith("--") && arg.contains('=')) {
            val k = arg.substring(2, arg.indexOf('='))
            m[k] = arg.substring(arg.indexOf('=') + 1)
        }
        return m
    }

    private fun lanIps(): List<String> {
        val out = ArrayList<String>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) out.add(addr.hostAddress ?: continue)
                }
            }
        } catch (_: Throwable) {}
        if (out.isEmpty()) out.add("<phone-ip>")
        return out
    }
}
