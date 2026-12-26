package dev.silas.appstream.helper

import android.os.IBinder

/**
 * Turns the phone's own (physical) display off while the stream runs, the way
 * `scrcpy --turn-screen-off` does. With the main screen explicitly powered off — rather than
 * left to doze/lock on its own — the virtual display's independent group keeps rendering and
 * the target app stays resumed. Restored to NORMAL on shutdown.
 *
 * Only the physical display token is touched, never the virtual display, so the stream is
 * unaffected.
 */
object PowerControl {
    private const val POWER_MODE_OFF = 0
    private const val POWER_MODE_NORMAL = 2

    fun turnMainDisplayOff() = setMode(POWER_MODE_OFF)
    fun turnMainDisplayOn() = setMode(POWER_MODE_NORMAL)

    private fun setMode(mode: Int) {
        val token = physicalDisplayToken() ?: error("no physical display token")
        Class.forName("android.view.SurfaceControl")
            .getMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType)
            .invoke(null, token, mode)
    }

    private fun physicalDisplayToken(): IBinder? {
        // Android 14+ moved the physical-display token accessors from SurfaceControl to
        // android.hardware.display.DisplayControl; try that first, then the old SurfaceControl.
        for (cn in listOf("android.hardware.display.DisplayControl", "android.view.SurfaceControl")) {
            try {
                val c = Class.forName(cn)
                val ids = c.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
                if (ids.isNotEmpty()) {
                    return c.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
                        .invoke(null, ids[0]) as IBinder
                }
            } catch (_: Throwable) {}
        }
        return try {
            Class.forName("android.view.SurfaceControl").getMethod("getInternalDisplayToken").invoke(null) as IBinder
        } catch (_: Throwable) {
            null
        }
    }
}
