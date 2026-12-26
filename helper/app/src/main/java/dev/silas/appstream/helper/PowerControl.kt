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
        val sc = Class.forName("android.view.SurfaceControl")
        val token = physicalDisplayToken(sc) ?: error("no physical display token")
        sc.getMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType)
            .invoke(null, token, mode)
    }

    private fun physicalDisplayToken(sc: Class<*>): IBinder? {
        // Android 10+: getPhysicalDisplayIds() -> getPhysicalDisplayToken(long)
        try {
            val ids = sc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
            if (ids.isNotEmpty()) {
                return sc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
                    .invoke(null, ids[0]) as IBinder
            }
        } catch (_: Throwable) {}
        // Older: getInternalDisplayToken()
        return try {
            sc.getMethod("getInternalDisplayToken").invoke(null) as IBinder
        } catch (_: Throwable) {
            null
        }
    }
}
