package dev.silas.appstream.helper

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Surface
import kotlin.math.hypot

/**
 * The phone-side chain, done the way scrcpy's `--new-display` does it (proven working on
 * this phone): a **trusted** virtual display via the public DisplayManager, then the shell's
 * own `am start --display` and `input -d` commands to launch and drive the target app. We
 * run as the shell user, so those commands and the ADD_TRUSTED_DISPLAY the trusted-display
 * flag needs are available.
 *
 * This avoids the VirtualDeviceManager @SystemApi classes (not in the public SDK) entirely.
 * The nicer VirtualDevice path (virtual touchscreen, lock handling, secure-window signals)
 * is a later upgrade once the chain is proven.
 */
class VirtualStack(ctx: Context) {

    private val pm = ctx.packageManager

    // The DisplayManager must report the shell package (see FakeContext), or the service
    // rejects createVirtualDisplay with "packageName must match the owner uid". Its
    // (Context) constructor is @hide, so build it reflectively on a FakeContext.
    private val dm: DisplayManager = run {
        val fake = FakeContext(ctx)
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        ctor.newInstance(fake) as DisplayManager
    }
    private var vd: VirtualDisplay? = null
    var displayId: Int = -1; private set
    private var w = 0
    private var h = 0

    // Virtual display flags. The public ints are documented; the rest are passed as raw bit
    // values because the constants are @hide — the system enforces the permission (shell has
    // ADD_TRUSTED_DISPLAY), it does not reject the bits. Values from AOSP DisplayManager.
    private val FLAG_PUBLIC = 1 shl 0              // 1
    private val FLAG_OWN_CONTENT_ONLY = 1 shl 3    // 8     (show only the app we place here)
    private val FLAG_TRUSTED = 1 shl 10            // 1024  (host arbitrary apps, accept input)
    private val FLAG_OWN_DISPLAY_GROUP = 1 shl 11  // 2048  (own group: doesn't sleep with the main screen)
    private val FLAG_ALWAYS_UNLOCKED = 1 shl 12    // 4096  (usable while the phone is locked)
    private val FLAG_OWN_FOCUS = 1 shl 14          // 16384 (API 35: keep focus here so the app isn't yanked to display 0)

    fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int) {
        w = width; h = height
        // Flag set mirrors scrcpy's for a hosting display; OWN_FOCUS is what stops the task
        // being reparented to display 0 when the main screen takes focus.
        val flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_TRUSTED or
            FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
        vd = dm.createVirtualDisplay("AppStream", width, height, dpi, surface, flags)
            ?: error("createVirtualDisplay returned null (flags/permission?)")
        displayId = vd!!.display.displayId
    }

    fun launch(pkg: String) {
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: error("no launch intent for $pkg (installed?)")
        val comp = intent.component ?: error("no launch component for $pkg")
        val out = exec(
            "am", "start", "--display", displayId.toString(),
            "-n", comp.flattenToShortString(),
            "--activity-single-top"
        )
        if (out.contains("Error", ignoreCase = true)) error("am start failed: $out")
    }

    // --- input: buffer a pointer gesture and replay it with `input -d <id>` ---
    private var downX = 0f; private var downY = 0f; private var moved = false

    /** x/y are display pixels. action 0=down 1=up 2=move. */
    fun onPointer(action: Int, x: Float, y: Float) {
        when (action) {
            0 -> { downX = x; downY = y; moved = false }
            2 -> if (hypot((x - downX).toDouble(), (y - downY).toDouble()) > 20) moved = true
            1 -> {
                if (moved) exec("input", "-d", displayId.toString(), "swipe",
                    downX.toInt().toString(), downY.toInt().toString(),
                    x.toInt().toString(), y.toInt().toString(), "120")
                else exec("input", "-d", displayId.toString(), "tap",
                    x.toInt().toString(), y.toInt().toString())
            }
        }
    }

    /** Best-effort: the package/activity on top of our display, or null if it can't be read. */
    fun topActivityOnDisplay(): String? {
        val out = exec("dumpsys", "activity", "activities")
        val marker = "Display #$displayId"
        val idx = out.indexOf(marker)
        if (idx < 0) return null
        val section = out.substring(idx, minOf(out.length, idx + 3000))
        // Look for a resumed/top activity component (pkg/activity) in this display's section.
        val m = Regex("(?:ResumedActivity|topResumedActivity|mResumedActivity)[^\\n]*?(\\S+/\\S+)").find(section)
            ?: Regex("ActivityRecord\\{[^}]*\\s(\\S+/\\S+)").find(section)
        return m?.groupValues?.get(1)
    }

    fun close() { try { vd?.release() } catch (_: Throwable) {} }

    private fun exec(vararg cmd: String): String {
        return try {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            out
        } catch (t: Throwable) { "exec error: ${t.message}" }
    }
}
