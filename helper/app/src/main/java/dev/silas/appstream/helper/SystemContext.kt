package dev.silas.appstream.helper

import android.content.Context
import android.os.Looper

/**
 * We run under `app_process`, so there is no Application and no Context. VirtualDeviceManager
 * and CompanionDeviceManager both need a real system-bound Context, so we obtain one the way
 * command-line Android tools do: ActivityThread.systemMain() builds an ActivityThread with the
 * main Looper prepared, and getSystemContext() hands back a Context bound to the system,
 * running under our uid (shell). The permission checks that gate the virtual-device APIs are
 * per-uid, and the shell uid holds CREATE_VIRTUAL_DEVICE, so this context passes them.
 *
 * HIGHEST-RISK STEP: both methods are @hide/@UnsupportedAppUsage. If this throws on-device,
 * everything downstream is moot — Main logs it as the first failing step.
 */
object SystemContext {
    @Volatile private var cached: Context? = null

    fun get(): Context {
        cached?.let { return it }
        // ActivityThread.systemMain() prepares the main Looper itself; don't pre-prepare.
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val activityThread = activityThreadClass.getMethod("systemMain").invoke(null)
        val ctx = activityThreadClass.getMethod("getSystemContext").invoke(activityThread) as Context
        cached = ctx
        return ctx
    }

    /** Must exist before we create a VirtualDeviceManager (it posts callbacks to it). */
    fun ensureMainLooper() {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
    }
}
