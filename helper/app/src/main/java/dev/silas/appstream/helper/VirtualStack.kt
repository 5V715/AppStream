package dev.silas.appstream.helper

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.view.Surface
import kotlin.math.hypot

/**
 * Creates the display the target app runs on, then uses the shell's own `am start --display`
 * and `input -d` to launch and drive it.
 *
 * Two creation paths:
 *  - VirtualDevice (preferred): via VirtualDeviceManager (@SystemApi, reflected). The device
 *    gives its display an INDEPENDENT display group, which keeps rendering while the phone's
 *    own screen is off — the bare DisplayManager path leaves the display in group 0, which
 *    sleeps with the main screen (the cause of the stream going dark). Needs a companion
 *    association for the app-streaming role, created as shell via `cmd companiondevice`.
 *  - Legacy trusted display (fallback): public DisplayManager with trusted flags. Hosts apps
 *    but goes dark when the phone sleeps. Used only if the VirtualDevice path fails.
 */
const val APP_STREAMING_PROFILE = "android.app.role.COMPANION_DEVICE_APP_STREAMING"
private const val LOCK_STATE_ALWAYS_UNLOCKED = 1

class VirtualStack(private val ctx: Context) {

    private val pm = ctx.packageManager
    var displayId: Int = -1; private set
    var usingVirtualDevice = false; private set
    private var w = 0
    private var h = 0
    private var device: Any? = null           // VirtualDeviceManager.VirtualDevice (reflected)
    private var legacyDisplay: VirtualDisplay? = null

    // ---- display creation ----

    fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int, prefer: String = "legacy",
                      systemDecorations: Boolean = false) {
        w = width; h = height
        if (prefer == "legacy") {
            // scrcpy's proven path: an own-group trusted display + turning the phone screen off
            // (PowerControl) keeps rendering with the phone unattended.
            createViaLegacy(surface, width, height, dpi, systemDecorations)
            usingVirtualDevice = false
            Log.i("  display via legacy own-group trusted display")
            displayId.let { Log.i("  (use --path=vd to try the VirtualDevice path instead)") }
            return
        }
        try {
            createViaVirtualDevice(surface, width, height, dpi)
            usingVirtualDevice = true
            Log.i("  display via VirtualDevice (independent group — survives screen-off)")
        } catch (t: Throwable) {
            // Reflection wraps the real error in InvocationTargetException.targetException.
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException
                ?: (t as? java.lang.reflect.UndeclaredThrowableException)?.undeclaredThrowable
                ?: t.cause ?: t
            Log.e("  VirtualDevice path failed: ${cause.javaClass.name}: ${cause.message}")
            cause.stackTrace.take(8).forEach { Log.e("    at $it") }
            createViaLegacy(surface, width, height, dpi, systemDecorations)
            usingVirtualDevice = false
            Log.i("  display via legacy trusted display (may sleep with the phone screen)")
        }
    }

    private fun createViaVirtualDevice(surface: Surface, width: Int, height: Int, dpi: Int) {
        val assoc = ensureAssociation()
        if (assoc < 0) error("no app-streaming association and couldn't create one")
        Log.i("  using association id $assoc")

        // Build the VirtualDeviceManager on a shell-package context, or createVirtualDevice
        // looks the association up under package "android" and fails with "No association".
        val vdm = virtualDeviceManagerAsShell()
        val paramsCls = Class.forName("android.companion.virtual.VirtualDeviceParams")
        val builderCls = Class.forName("android.companion.virtual.VirtualDeviceParams\$Builder")
        val builder = builderCls.getConstructor().newInstance()
        builderCls.getMethod("setName", String::class.java).invoke(builder, "AppStream")
        builderCls.getMethod("setLockState", Int::class.javaPrimitiveType)
            .invoke(builder, LOCK_STATE_ALWAYS_UNLOCKED)
        val params = builderCls.getMethod("build").invoke(builder)

        val createVd = Class.forName("android.companion.virtual.VirtualDeviceManager")
            .getMethod("createVirtualDevice", Int::class.javaPrimitiveType, paramsCls)
        device = createVd.invoke(vdm, assoc, params) ?: error("createVirtualDevice returned null")

        val config = VirtualDisplayConfig.Builder("AppStream", width, height, dpi)
            .setSurface(surface)
            .setFlags(
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            .build()
        // VirtualDevice.createVirtualDisplay(VirtualDisplayConfig, Executor, VirtualDisplay.Callback)
        val m = device!!.javaClass.methods.firstOrNull {
            it.name == "createVirtualDisplay" && it.parameterTypes.size == 3
        } ?: error("no createVirtualDisplay(3) on VirtualDevice")
        val vd = m.invoke(device, config, null, null) as VirtualDisplay
        displayId = vd.display.displayId
        // The surface passed in the config doesn't always get bound as the display's output on
        // the VDM path (SurfaceFlinger pushes 0 frames). Bind it explicitly.
        try {
            vd.surface = surface
            Log.i("  bound encoder surface to display $displayId explicitly")
        } catch (t: Throwable) {
            Log.e("  setSurface failed: ${t.message}")
        }
        // An independent display group starts unpowered and won't render; a SCREEN_BRIGHT wake
        // lock bound to this display id powers its group and keeps it awake with the phone off.
        acquireDisplayWakeLock(displayId)
    }

    private val displayWakeLocks = ArrayList<android.os.IBinder>()   // released if garbage collected

    private fun acquireDisplayWakeLock(displayId: Int) {
        try {
            val pmBinder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "power") as android.os.IBinder
            val ipm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, pmBinder)
            val lock = android.os.Binder()
            val m = ipm.javaClass.methods.filter { it.name == "acquireWakeLock" }
                .maxByOrNull { it.parameterTypes.size } ?: error("no acquireWakeLock method")
            val strs = arrayOf<String?>("appstream:display", "com.android.shell", null) // tag, pkg, historyTag
            var intIdx = 0; var strIdx = 0
            val SCREEN_BRIGHT_WAKE_LOCK = 0x0000000a
            val args = Array<Any?>(m.parameterTypes.size) { i ->
                when (m.parameterTypes[i]) {
                    android.os.IBinder::class.java -> lock
                    Int::class.javaPrimitiveType -> if (intIdx++ == 0) SCREEN_BRIGHT_WAKE_LOCK else displayId
                    String::class.java -> strs.getOrNull(strIdx++)
                    else -> null // WorkSource, IWakeLockCallback
                }
            }
            m.invoke(ipm, *args)
            displayWakeLocks.add(lock)
            Log.i("  acquired SCREEN_BRIGHT wake lock on display $displayId")
        } catch (t: Throwable) {
            Log.e("  display wake lock failed: ${t.message}")
        }
    }

    /** VirtualDeviceManager bound to a com.android.shell context (so association lookup works). */
    private fun virtualDeviceManagerAsShell(): Any {
        val fake = FakeContext(ctx)
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "virtualdevice")
            ?: error("virtualdevice service not registered")
        val ifaceCls = Class.forName("android.companion.virtual.IVirtualDeviceManager")
        val iface = Class.forName("android.companion.virtual.IVirtualDeviceManager\$Stub")
            .getMethod("asInterface", android.os.IBinder::class.java)
            .invoke(null, binder)
        val vdmCls = Class.forName("android.companion.virtual.VirtualDeviceManager")
        val ctor = vdmCls.declaredConstructors.firstOrNull { c ->
            c.parameterTypes.size == 2 && c.parameterTypes.any { it == Context::class.java }
        } ?: error("no VirtualDeviceManager(iface, Context) constructor")
        ctor.isAccessible = true
        val args = ctor.parameterTypes.map { if (it == Context::class.java) fake else iface }
        return ctor.newInstance(*args.toTypedArray())
    }

    // hidden DisplayManager flag bits (system enforces the permission, not the bits)
    private val FLAG_PUBLIC = 1 shl 0
    private val FLAG_OWN_CONTENT_ONLY = 1 shl 3
    private val FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9
    private val FLAG_TRUSTED = 1 shl 10
    private val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    private val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private val FLAG_OWN_FOCUS = 1 shl 14

    private fun createViaLegacy(surface: Surface, width: Int, height: Int, dpi: Int, systemDecorations: Boolean) {
        // DisplayManager built on a shell-package FakeContext (or the owner-uid check fails).
        val fake = FakeContext(ctx)
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        val dm = ctor.newInstance(fake) as DisplayManager
        var flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_TRUSTED or
            FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
        // Desktop mode: show system decorations (nav/status bar) so the display can host a home
        // launcher and be navigated like a secondary screen, not just one pinned app.
        if (systemDecorations) flags = flags or FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS
        legacyDisplay = dm.createVirtualDisplay("AppStream", width, height, dpi, surface, flags)
            ?: error("createVirtualDisplay returned null")
        displayId = legacyDisplay!!.display.displayId
        // The own-group display dozes after ~10s unless its group is held awake. A PARTIAL wake
        // lock only keeps the CPU up; a SCREEN_BRIGHT lock bound to this display id keeps the
        // display's power group on, so it keeps rendering with the phone screen off.
        acquireDisplayWakeLock(displayId)
    }

    /**
     * Find (or create) a SELF-MANAGED app-streaming association owned by shell.
     * createVirtualDevice only accepts self-managed associations; `cmd companiondevice
     * associate` takes a trailing SELF_MANAGED arg, and the association isn't in the store the
     * instant the command returns, so we poll.
     */
    private fun ensureAssociation(): Int {
        findSelfManagedAssoc()?.let { Log.i("  reusing self-managed association $it"); return it }
        exec("cmd", "companiondevice", "associate", "0", "com.android.shell",
            "02:00:00:00:00:01", APP_STREAMING_PROFILE, "true")
        repeat(15) {
            findSelfManagedAssoc()?.let { Log.i("  created self-managed association $it"); return it }
            Thread.sleep(200)
        }
        // last-resort diagnostic so we can see what the store actually holds
        Log.e("  association not found after associate. list:\n" + exec("cmd", "companiondevice", "list", "0"))
        return -1
    }

    private fun findSelfManagedAssoc(): Int? {
        for (block in exec("cmd", "companiondevice", "list", "0").split("Association{").drop(1)) {
            if (block.contains("com.android.shell") && block.contains(APP_STREAMING_PROFILE) &&
                block.contains("mSelfManaged=true")) {
                Regex("mId=(\\d+)").find(block)?.let { return it.groupValues[1].toInt() }
            }
        }
        return null
    }

    // ---- launch & input (shell commands, target the display by id) ----

    fun launch(pkg: String) {
        val intent = pm.getLaunchIntentForPackage(pkg) ?: error("no launch intent for $pkg (installed?)")
        val comp = intent.component ?: error("no launch component for $pkg")
        val out = exec("am", "start", "--display", displayId.toString(),
            "-n", comp.flattenToShortString(), "--activity-single-top")
        if (out.contains("Error", ignoreCase = true)) error("am start failed: $out")
    }

    private var downX = 0f; private var downY = 0f; private var moved = false
    fun onPointer(action: Int, x: Float, y: Float) {
        when (action) {
            0 -> { downX = x; downY = y; moved = false }
            2 -> if (hypot((x - downX).toDouble(), (y - downY).toDouble()) > 20) moved = true
            1 -> if (moved) exec("input", "-d", displayId.toString(), "swipe",
                    downX.toInt().toString(), downY.toInt().toString(), x.toInt().toString(), y.toInt().toString(), "120")
                else exec("input", "-d", displayId.toString(), "tap", x.toInt().toString(), y.toInt().toString())
        }
    }

    fun typeText(s: String) {
        if (s.isEmpty()) return
        // `input text` reads a space as the arg separator; %s is its literal-space escape.
        exec("input", "-d", displayId.toString(), "text", s.replace(" ", "%s"))
    }

    fun sendKey(code: String) {
        val c = code.toIntOrNull() ?: return
        exec("input", "-d", displayId.toString(), "keyevent", c.toString())
    }

    private fun lockNow() {
        // Sleeping alone locks only after the "lock after screen timeout" delay from the settings.
        // Straight to the service: WindowManagerGlobal needs app start-up state that we don't have.
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window")
        val wms = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
        wms.javaClass.getMethod("lockNow", android.os.Bundle::class.java).invoke(wms, null)
    }
    /** Wakes the shared power group, then sets the panel once Android has finished turning it on. */
    private fun wakeWithPanel(on: Boolean, pm: android.os.PowerManager) {
        exec("input", "-d", displayId.toString(), "keyevent", "224")
        for (i in 1..20) { if (PowerControl.phoneAwake(pm)) break; Thread.sleep(100) }
        repeat(3) { Thread.sleep(400); PowerControl.panelPower(on) }
    }

    /**
     * Phone locked and dark, stream running. Where our display has its own power group, sleeping the
     * phone is enough. Android 17 may keep both in one group; then the stream would sleep too, so the
     * phone stays awake behind its lock screen with only the panel switched off.
     */
    fun lockPhone() {
        try { lockNow() } catch (t: Throwable) { Log.e("  lockNow failed: ${(t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t}") }
        exec("input", "keyevent", "223")
        Thread.sleep(1500)
        if (legacyDisplay?.display?.state == android.view.Display.STATE_ON) { Log.i("  phone locked and asleep"); return }
        acquireDisplayWakeLock(0)
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        wakeWithPanel(false, pm)
        Log.i("  phone locked, panel off (stream shares its power state)")
        Thread {
            val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
            var dark = true; var idleSince = 0L
            while (true) try {
                Thread.sleep(200)
                val now = android.os.SystemClock.elapsedRealtime()
                if (!PowerControl.phoneAwake(pm)) {
                    // The power button was pressed: it toggles the phone's screen, not the stream.
                    lockNow(); dark = !dark
                    wakeWithPanel(!dark, pm); idleSince = now
                    Log.i("  power button: phone screen ${if (dark) "off" else "on"}")
                } else if (!dark) {
                    if (!km.isKeyguardLocked) idleSince = now
                    else if (now - idleSince > 30_000) { dark = true; PowerControl.panelPower(false); Log.i("  lock screen idle: panel off") }
                }
            } catch (t: Throwable) { Log.e("  power watch: $t"); Thread.sleep(2000) }
        }.apply { isDaemon = true }.start()
    }

    /** Otherwise the screen timeout would lock the phone, and the desktop with it. */
    fun keepPhoneAwake() = acquireDisplayWakeLock(0)

    /** Dark panel, but the phone stays awake and unlocked. False if this phone can't do it. */
    fun darkenPhoneScreen(): Boolean = try {
        PowerControl.panelPower(false).also { Log.i("  phone panel OFF, phone stays unlocked: $it") }
    } catch (t: Throwable) {
        Log.e("  panel off failed: ${(t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t}"); false
    }

    fun topActivityOnDisplay(): String? {
        val out = exec("dumpsys", "activity", "activities")
        val idx = out.indexOf("Display #$displayId")
        if (idx < 0) return null
        val section = out.substring(idx, minOf(out.length, idx + 3000))
        val m = Regex("(?:ResumedActivity|topResumedActivity|mResumedActivity)[^\\n]*?(\\S+/\\S+)").find(section)
            ?: Regex("ActivityRecord\\{[^}]*\\s(\\S+/\\S+)").find(section)
        return m?.groupValues?.get(1)
    }

    fun close() {
        try { legacyDisplay?.release() } catch (_: Throwable) {}
        try { device?.javaClass?.getMethod("close")?.invoke(device) } catch (_: Throwable) {}
    }

    private fun exec(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(); out
    } catch (t: Throwable) { "exec error: ${t.message}" }
}
